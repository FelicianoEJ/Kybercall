use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use libsignal_protocol::{GenericSignedPreKey, IdentityKeyPair, KyberPreKeyRecord, PreKeyRecord, SignedPreKeyRecord};
use rusqlite::{Connection, OptionalExtension, params};
use kybercall_crypto::{DEFAULT_DEVICE_ID, GeneratedLocalIdentity};
use zeroize::Zeroize;

use crate::error::{StorageError, StorageResult};
use crate::models::{
    CallLogRecord, ChatAttachmentRecord, ChatDeliveryState, ChatMessageRecord, ChatThreadSummary,
    ContactRecord, FileTransferRecord, FileTransferStatus, GroupChatRecord, GroupMessageRecord,
    LocalDeviceRecord, NetworkProfile, PendingDeliveryRecord, TrustState,
};
use crate::signal_store::SignalStoreHandles;

const SCHEMA_SQL: &str = r#"
CREATE TABLE IF NOT EXISTS local_device (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    display_name TEXT NOT NULL,
    registration_id INTEGER NOT NULL,
    device_id INTEGER NOT NULL,
    identity_key_pair BLOB NOT NULL,
    iroh_secret_key BLOB NOT NULL,
    active_signed_prekey_id INTEGER NOT NULL,
    active_kyber_prekey_id INTEGER NOT NULL,
    next_one_time_prekey_id INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS signal_identities (
    address_name TEXT NOT NULL,
    device_id INTEGER NOT NULL,
    identity_key BLOB NOT NULL,
    trusted INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY (address_name, device_id)
);

CREATE TABLE IF NOT EXISTS signal_sessions (
    address_name TEXT NOT NULL,
    device_id INTEGER NOT NULL,
    session_record BLOB NOT NULL,
    PRIMARY KEY (address_name, device_id)
);

CREATE TABLE IF NOT EXISTS signal_prekeys (
    prekey_id INTEGER PRIMARY KEY,
    record BLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS signal_signed_prekeys (
    signed_prekey_id INTEGER PRIMARY KEY,
    record BLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS signal_kyber_prekeys (
    kyber_prekey_id INTEGER PRIMARY KEY,
    record BLOB NOT NULL,
    is_last_resort INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS signal_kyber_used_base_keys (
    kyber_prekey_id INTEGER NOT NULL,
    signed_prekey_id INTEGER NOT NULL,
    base_key BLOB NOT NULL,
    PRIMARY KEY (kyber_prekey_id, signed_prekey_id, base_key)
);

CREATE TABLE IF NOT EXISTS contacts (
    peer_id TEXT PRIMARY KEY,
    alias TEXT NOT NULL,
    identity_key BLOB NOT NULL,
    registration_id INTEGER NOT NULL,
    device_id INTEGER NOT NULL,
    iroh_endpoint_id BLOB NOT NULL,
    trust_state TEXT NOT NULL,
    relay_hints_json TEXT NOT NULL,
    pair_tag_secret BLOB NOT NULL,
    created_at_ms INTEGER NOT NULL,
    last_verified_at_ms INTEGER,
    preferred_photo_quality INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS network_profiles (
    id TEXT PRIMARY KEY,
    profile_json TEXT NOT NULL,
    is_active INTEGER NOT NULL DEFAULT 0,
    updated_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS call_history (
    call_id TEXT PRIMARY KEY,
    peer_id TEXT NOT NULL,
    outgoing INTEGER NOT NULL,
    with_video INTEGER NOT NULL,
    started_at_ms INTEGER NOT NULL,
    duration_secs INTEGER NOT NULL,
    outcome TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS chat_messages (
    message_id TEXT PRIMARY KEY,
    peer_id TEXT NOT NULL,
    outgoing INTEGER NOT NULL,
    text_utf8 TEXT NOT NULL,
    sent_at_ms INTEGER NOT NULL,
    delivery_state TEXT NOT NULL,
    read_at_ms INTEGER
);

CREATE INDEX IF NOT EXISTS idx_chat_messages_peer_time
    ON chat_messages(peer_id, sent_at_ms);

CREATE TABLE IF NOT EXISTS chat_attachments (
    message_id TEXT PRIMARY KEY,
    file_name TEXT NOT NULL,
    mime_type TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    data BLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS chat_groups (
    group_id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    created_at_ms INTEGER NOT NULL,
    updated_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS chat_group_members (
    group_id TEXT NOT NULL,
    peer_id TEXT NOT NULL,
    added_at_ms INTEGER NOT NULL,
    PRIMARY KEY (group_id, peer_id),
    FOREIGN KEY (group_id) REFERENCES chat_groups(group_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS group_messages (
    message_id TEXT PRIMARY KEY,
    group_id TEXT NOT NULL,
    sender_peer_id TEXT NOT NULL,
    sender_alias TEXT NOT NULL,
    outgoing INTEGER NOT NULL,
    text_utf8 TEXT NOT NULL,
    sent_at_ms INTEGER NOT NULL,
    delivery_state TEXT NOT NULL,
    read_at_ms INTEGER,
    FOREIGN KEY (group_id) REFERENCES chat_groups(group_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_group_messages_group_time
    ON group_messages(group_id, sent_at_ms);

CREATE TABLE IF NOT EXISTS group_attachments (
    message_id TEXT PRIMARY KEY,
    file_name TEXT NOT NULL,
    mime_type TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    data BLOB NOT NULL
);

CREATE TABLE IF NOT EXISTS pending_deliveries (
    queue_id TEXT PRIMARY KEY,
    target_peer_id TEXT NOT NULL,
    message_id TEXT NOT NULL,
    group_id TEXT,
    created_at_ms INTEGER NOT NULL,
    UNIQUE(target_peer_id, message_id)
);

CREATE INDEX IF NOT EXISTS idx_pending_deliveries_peer
    ON pending_deliveries(target_peer_id, created_at_ms);

CREATE TABLE IF NOT EXISTS file_transfers (
    transfer_id TEXT PRIMARY KEY,
    message_id TEXT NOT NULL UNIQUE,
    peer_id TEXT NOT NULL,
    group_id TEXT,
    outgoing INTEGER NOT NULL,
    file_name TEXT NOT NULL,
    mime_type TEXT NOT NULL,
    total_bytes INTEGER NOT NULL,
    chunk_size INTEGER NOT NULL,
    total_chunks INTEGER NOT NULL,
    completed_chunks INTEGER NOT NULL DEFAULT 0,
    file_key BLOB NOT NULL,
    file_nonce BLOB NOT NULL,
    file_sha256 BLOB NOT NULL,
    preview_jpeg BLOB,
    status TEXT NOT NULL,
    created_at_ms INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_file_transfers_msg
    ON file_transfers(message_id);
"#;

/// Encrypted SQLCipher vault holding all Signal Protocol state, contacts,
/// call logs, chunked file transfer keys, and user-extensible network profiles.
#[derive(Clone)]
pub struct KybercallVault {
    conn: Arc<Mutex<Connection>>,
    blob_dir: PathBuf,
}

impl KybercallVault {
    /// Opens (or creates) an encrypted SQLCipher database at `path` using a 32-byte key.
    pub fn open<P: AsRef<Path>>(path: P, key: &[u8]) -> StorageResult<Self> {
        if key.len() != 32 {
            return Err(StorageError::InvalidVaultKeyLength(key.len()));
        }
        let db_path = path.as_ref();
        let blob_dir = db_path
            .parent()
            .filter(|p| !p.as_os_str().is_empty())
            .map(|p| p.join("e2ee_blobs"))
            .unwrap_or_else(|| PathBuf::from("e2ee_blobs"));
        let conn = Connection::open(db_path)?;
        Self::configure_and_migrate(conn, key, blob_dir)
    }

    /// Opens an in-memory encrypted SQLCipher database (for automated tests).
    pub fn open_in_memory(key: &[u8]) -> StorageResult<Self> {
        if key.len() != 32 {
            return Err(StorageError::InvalidVaultKeyLength(key.len()));
        }
        let unique: u64 = rand::random();
        let blob_dir = std::env::temp_dir().join(format!("kybercall-e2ee-blobs-{unique:016x}"));
        let conn = Connection::open_in_memory()?;
        Self::configure_and_migrate(conn, key, blob_dir)
    }

    /// Directory where per-file AES-256-GCM encrypted chunked transfer blobs are stored at rest.
    pub fn blob_dir(&self) -> &Path {
        &self.blob_dir
    }

    /// Returns the on-disk path for an encrypted chunked file transfer blob (`<blob_dir>/<transfer_id>.enc`).
    pub fn blob_path(&self, transfer_id: &str) -> PathBuf {
        let safe: String = transfer_id
            .chars()
            .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
            .take(64)
            .collect();
        self.blob_dir.join(format!("{safe}.enc"))
    }

    fn configure_and_migrate(
        conn: Connection,
        key: &[u8],
        blob_dir: PathBuf,
    ) -> StorageResult<Self> {
        // Ensure linkers retain the custom pure-Rust SQLCipher crypto provider symbol.
        std::hint::black_box(
            crate::sqlcipher_provider::kybercall_sqlcipher_provider_setup as *const (),
        );
        let mut hex_key = hex::encode(key);
        let mut pragma = format!("PRAGMA key = \"x'{hex_key}'\";");
        let exec_res = conn.execute_batch(&pragma);
        hex_key.zeroize();
        pragma.zeroize();
        exec_res?;

        // Force SQLCipher to read page 1 immediately so wrong keys fail fast here.
        conn.query_row("SELECT count(*) FROM sqlite_master", [], |r| r.get::<_, i64>(0))
            .map_err(|_| StorageError::VaultUnlockFailed)?;

        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA synchronous = FULL;
             PRAGMA foreign_keys = ON;",
        )?;
        conn.execute_batch(SCHEMA_SQL)?;
        // Idempotent migrations for existing v1.0.0 vaults.
        let _ = conn.execute(
            "ALTER TABLE chat_attachments ADD COLUMN duration_ms INTEGER NOT NULL DEFAULT 0",
            [],
        );
        let _ = conn.execute(
            "ALTER TABLE contacts ADD COLUMN preferred_photo_quality INTEGER NOT NULL DEFAULT 0",
            [],
        );

        let vault = Self {
            conn: Arc::new(Mutex::new(conn)),
            blob_dir,
        };
        vault.ensure_default_network_profile()?;
        Ok(vault)
    }

    /// Returns split `libsignal-protocol` store handles backed by this SQLCipher vault.
    pub fn signal_stores(&self) -> SignalStoreHandles {
        SignalStoreHandles::new(self.conn.clone())
    }

    /// Initializes the local device identity and initial prekey material if not yet created.
    pub fn initialize_local_device(
        &self,
        display_name: &str,
        iroh_secret_key: [u8; 32],
        generated: &GeneratedLocalIdentity,
    ) -> StorageResult<LocalDeviceRecord> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;

        let identity_pair_bytes = generated.identity_key_pair.serialize();
        let signed_id: u32 = generated.signed_pre_key.id()?.into();
        let kyber_id: u32 = generated.kyber_last_resort.id()?.into();
        let next_otpk = (generated.one_time_pre_keys.len() as u32) + 1;

        tx.execute(
            "INSERT OR REPLACE INTO local_device
             (id, display_name, registration_id, device_id, identity_key_pair, iroh_secret_key,
              active_signed_prekey_id, active_kyber_prekey_id, next_one_time_prekey_id)
             VALUES (1, ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![
                display_name,
                generated.registration_id,
                DEFAULT_DEVICE_ID,
                identity_pair_bytes.as_ref(),
                iroh_secret_key.as_slice(),
                signed_id,
                kyber_id,
                next_otpk
            ],
        )?;

        tx.execute(
            "INSERT OR REPLACE INTO signal_signed_prekeys (signed_prekey_id, record) VALUES (?1, ?2)",
            params![signed_id, generated.signed_pre_key.serialize()?],
        )?;

        tx.execute(
            "INSERT OR REPLACE INTO signal_kyber_prekeys (kyber_prekey_id, record, is_last_resort) VALUES (?1, ?2, 1)",
            params![kyber_id, generated.kyber_last_resort.serialize()?],
        )?;

        for otpk in &generated.one_time_pre_keys {
            let id: u32 = otpk.id()?.into();
            tx.execute(
                "INSERT OR REPLACE INTO signal_prekeys (prekey_id, record) VALUES (?1, ?2)",
                params![id, otpk.serialize()?],
            )?;
        }

        tx.commit()?;

        Ok(LocalDeviceRecord {
            display_name: display_name.to_string(),
            registration_id: generated.registration_id,
            device_id: DEFAULT_DEVICE_ID,
            identity_public_key: generated.identity_key_pair.identity_key().serialize().to_vec(),
            iroh_secret_key,
            active_signed_prekey_id: signed_id,
            active_kyber_prekey_id: kyber_id,
            next_one_time_prekey_id: next_otpk,
        })
    }

    pub fn load_local_device(&self) -> StorageResult<Option<LocalDeviceRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let row = conn
            .query_row(
                "SELECT display_name, registration_id, device_id, identity_key_pair, iroh_secret_key,
                        active_signed_prekey_id, active_kyber_prekey_id, next_one_time_prekey_id
                 FROM local_device WHERE id = 1",
                [],
                |r| {
                    let display_name: String = r.get(0)?;
                    let registration_id: u32 = r.get(1)?;
                    let device_id: u32 = r.get(2)?;
                    let pair_bytes: Vec<u8> = r.get(3)?;
                    let iroh_bytes: Vec<u8> = r.get(4)?;
                    let active_spk: u32 = r.get(5)?;
                    let active_kpk: u32 = r.get(6)?;
                    let next_otpk: u32 = r.get(7)?;
                    Ok((
                        display_name,
                        registration_id,
                        device_id,
                        pair_bytes,
                        iroh_bytes,
                        active_spk,
                        active_kpk,
                        next_otpk,
                    ))
                },
            )
            .optional()?;

        let Some((
            display_name,
            registration_id,
            device_id,
            pair_bytes,
            iroh_bytes,
            active_signed_prekey_id,
            active_kyber_prekey_id,
            next_one_time_prekey_id,
        )) = row
        else {
            return Ok(None);
        };

        let pair = IdentityKeyPair::try_from(pair_bytes.as_slice())?;
        let mut iroh_secret_key = [0u8; 32];
        if iroh_bytes.len() != 32 {
            return Err(StorageError::Serialization("corrupt iroh secret key".into()));
        }
        iroh_secret_key.copy_from_slice(&iroh_bytes);

        Ok(Some(LocalDeviceRecord {
            display_name,
            registration_id,
            device_id,
            identity_public_key: pair.identity_key().serialize().to_vec(),
            iroh_secret_key,
            active_signed_prekey_id,
            active_kyber_prekey_id,
            next_one_time_prekey_id,
        }))
    }

    pub fn load_identity_key_pair(&self) -> StorageResult<IdentityKeyPair> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let bytes: Vec<u8> = conn
            .query_row(
                "SELECT identity_key_pair FROM local_device WHERE id = 1",
                [],
                |r| r.get(0),
            )
            .optional()?
            .ok_or_else(|| StorageError::NotFound("local_device".into()))?;
        Ok(IdentityKeyPair::try_from(bytes.as_slice())?)
    }

    pub fn load_active_signed_prekey(&self) -> StorageResult<SignedPreKeyRecord> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let bytes: Vec<u8> = conn.query_row(
            "SELECT spk.record FROM signal_signed_prekeys spk
             JOIN local_device ld ON ld.active_signed_prekey_id = spk.signed_prekey_id
             WHERE ld.id = 1",
            [],
            |r| r.get(0),
        )?;
        Ok(SignedPreKeyRecord::deserialize(&bytes)?)
    }

    pub fn load_active_kyber_prekey(&self) -> StorageResult<KyberPreKeyRecord> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let bytes: Vec<u8> = conn.query_row(
            "SELECT kpk.record FROM signal_kyber_prekeys kpk
             JOIN local_device ld ON ld.active_kyber_prekey_id = kpk.kyber_prekey_id
             WHERE ld.id = 1",
            [],
            |r| r.get(0),
        )?;
        Ok(KyberPreKeyRecord::deserialize(&bytes)?)
    }

    pub fn save_rotated_prekeys(
        &self,
        signed_prekey: &SignedPreKeyRecord,
        kyber_last_resort: &KyberPreKeyRecord,
        new_one_time_prekeys: &[PreKeyRecord],
    ) -> StorageResult<()> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        let spk_id: u32 = signed_prekey.id()?.into();
        let kpk_id: u32 = kyber_last_resort.id()?.into();

        tx.execute(
            "INSERT OR REPLACE INTO signal_signed_prekeys (signed_prekey_id, record) VALUES (?1, ?2)",
            params![spk_id, signed_prekey.serialize()?],
        )?;
        tx.execute(
            "INSERT OR REPLACE INTO signal_kyber_prekeys (kyber_prekey_id, record, is_last_resort) VALUES (?1, ?2, 1)",
            params![kpk_id, kyber_last_resort.serialize()?],
        )?;
        let mut max_otpk: u32 = 0;
        for otpk in new_one_time_prekeys {
            let id: u32 = otpk.id()?.into();
            max_otpk = max_otpk.max(id);
            tx.execute(
                "INSERT OR REPLACE INTO signal_prekeys (prekey_id, record) VALUES (?1, ?2)",
                params![id, otpk.serialize()?],
            )?;
        }
        tx.execute(
            "UPDATE local_device
             SET active_signed_prekey_id = ?1,
                 active_kyber_prekey_id = ?2,
                 next_one_time_prekey_id = MAX(next_one_time_prekey_id, ?3)
             WHERE id = 1",
            params![spk_id, kpk_id, max_otpk.saturating_add(1)],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn update_display_name(&self, display_name: &str) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE local_device SET display_name = ?1 WHERE id = 1",
            params![display_name],
        )?;
        Ok(())
    }

    // ---- Contacts & Identity Trust ----

    pub fn upsert_contact(&self, contact: &ContactRecord) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let hints_json = serde_json::to_string(&contact.relay_hints)
            .map_err(|e| StorageError::Serialization(e.to_string()))?;
        conn.execute(
            "INSERT OR REPLACE INTO contacts
             (peer_id, alias, identity_key, registration_id, device_id, iroh_endpoint_id,
              trust_state, relay_hints_json, pair_tag_secret, created_at_ms, last_verified_at_ms,
              preferred_photo_quality)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
            params![
                contact.peer_id,
                contact.alias,
                contact.identity_key,
                contact.registration_id,
                contact.device_id,
                contact.iroh_endpoint_id.as_slice(),
                contact.trust_state.as_str(),
                hints_json,
                contact.pair_tag_secret.as_slice(),
                contact.created_at_ms,
                contact.last_verified_at_ms,
                contact.preferred_photo_quality,
            ],
        )?;
        Ok(())
    }

    pub fn get_contact(&self, peer_id: &str) -> StorageResult<Option<ContactRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.query_row(
            "SELECT peer_id, alias, identity_key, registration_id, device_id, iroh_endpoint_id,
                    trust_state, relay_hints_json, pair_tag_secret, created_at_ms, last_verified_at_ms,
                    preferred_photo_quality
             FROM contacts WHERE peer_id = ?1",
            params![peer_id],
            row_to_contact,
        )
        .optional()
        .map_err(Into::into)
    }

    pub fn get_contact_by_endpoint(&self, endpoint_id: &[u8; 32]) -> StorageResult<Option<ContactRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.query_row(
            "SELECT peer_id, alias, identity_key, registration_id, device_id, iroh_endpoint_id,
                    trust_state, relay_hints_json, pair_tag_secret, created_at_ms, last_verified_at_ms,
                    preferred_photo_quality
             FROM contacts WHERE iroh_endpoint_id = ?1",
            params![endpoint_id.as_slice()],
            row_to_contact,
        )
        .optional()
        .map_err(Into::into)
    }

    pub fn list_contacts(&self) -> StorageResult<Vec<ContactRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT peer_id, alias, identity_key, registration_id, device_id, iroh_endpoint_id,
                    trust_state, relay_hints_json, pair_tag_secret, created_at_ms, last_verified_at_ms,
                    preferred_photo_quality
             FROM contacts ORDER BY alias COLLATE NOCASE ASC",
        )?;
        let rows = stmt.query_map([], row_to_contact)?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r?);
        }
        Ok(out)
    }

    pub fn set_contact_preferred_photo_quality(
        &self,
        peer_id: &str,
        preferred_photo_quality: u32,
    ) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE contacts SET preferred_photo_quality = ?1 WHERE peer_id = ?2",
            params![preferred_photo_quality, peer_id],
        )?;
        Ok(())
    }

    pub fn set_contact_trust_state(
        &self,
        peer_id: &str,
        trust_state: TrustState,
        verified_at_ms: Option<i64>,
    ) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE contacts SET trust_state = ?1, last_verified_at_ms = COALESCE(?2, last_verified_at_ms)
             WHERE peer_id = ?3",
            params![trust_state.as_str(), verified_at_ms, peer_id],
        )?;
        Ok(())
    }

    /// Explicitly approves an updated remote `IdentityKey` after the user re-checks Safety Numbers.
    pub fn approve_identity_change(
        &self,
        peer_id: &str,
        device_id: u32,
        new_identity_key: &[u8],
        now_ms: i64,
    ) -> StorageResult<()> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        tx.execute(
            "INSERT OR REPLACE INTO signal_identities (address_name, device_id, identity_key, trusted)
             VALUES (?1, ?2, ?3, 1)",
            params![peer_id, device_id, new_identity_key],
        )?;
        tx.execute(
            "UPDATE contacts SET identity_key = ?1, trust_state = ?2, last_verified_at_ms = ?3
             WHERE peer_id = ?4",
            params![new_identity_key, TrustState::Unverified.as_str(), now_ms, peer_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    // ---- Runtime-Extensible Network Profiles ----

    fn ensure_default_network_profile(&self) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let count: i64 = conn.query_row("SELECT COUNT(*) FROM network_profiles", [], |r| r.get(0))?;
        if count == 0 {
            let default_profile = NetworkProfile::zero_server_lan_default();
            let json = serde_json::to_string(&default_profile)
                .map_err(|e| StorageError::Serialization(e.to_string()))?;
            conn.execute(
                "INSERT INTO network_profiles (id, profile_json, is_active, updated_at_ms)
                 VALUES (?1, ?2, 1, 0)",
                params![default_profile.id, json],
            )?;
        }
        Ok(())
    }

    pub fn save_network_profile(&self, profile: &NetworkProfile, make_active: bool, now_ms: i64) -> StorageResult<()> {
        profile.validate()?;
        let json = serde_json::to_string(profile)
            .map_err(|e| StorageError::Serialization(e.to_string()))?;
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        if make_active {
            tx.execute("UPDATE network_profiles SET is_active = 0", [])?;
        }
        tx.execute(
            "INSERT OR REPLACE INTO network_profiles (id, profile_json, is_active, updated_at_ms)
             VALUES (?1, ?2, ?3, ?4)",
            params![profile.id, json, i32::from(make_active), now_ms],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn set_active_network_profile(&self, profile_id: &str) -> StorageResult<NetworkProfile> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let json: String = conn
            .query_row(
                "SELECT profile_json FROM network_profiles WHERE id = ?1",
                params![profile_id],
                |r| r.get(0),
            )
            .optional()?
            .ok_or_else(|| StorageError::NotFound(format!("network_profile:{profile_id}")))?;
        let tx = conn.transaction()?;
        tx.execute("UPDATE network_profiles SET is_active = 0", [])?;
        tx.execute(
            "UPDATE network_profiles SET is_active = 1 WHERE id = ?1",
            params![profile_id],
        )?;
        tx.commit()?;
        serde_json::from_str(&json).map_err(|e| StorageError::Serialization(e.to_string()))
    }

    pub fn get_active_network_profile(&self) -> StorageResult<NetworkProfile> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let json: Option<String> = conn
            .query_row(
                "SELECT profile_json FROM network_profiles WHERE is_active = 1 LIMIT 1",
                [],
                |r| r.get(0),
            )
            .optional()?;
        match json {
            Some(j) => serde_json::from_str(&j).map_err(|e| StorageError::Serialization(e.to_string())),
            None => Ok(NetworkProfile::zero_server_lan_default()),
        }
    }

    pub fn list_network_profiles(&self) -> StorageResult<Vec<(NetworkProfile, bool)>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT profile_json, is_active FROM network_profiles ORDER BY is_active DESC, id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            let json: String = r.get(0)?;
            let active: i32 = r.get(1)?;
            Ok((json, active != 0))
        })?;
        let mut out = Vec::new();
        for row in rows {
            let (json, active) = row?;
            let profile: NetworkProfile = serde_json::from_str(&json)
                .map_err(|e| StorageError::Serialization(e.to_string()))?;
            out.push((profile, active));
        }
        Ok(out)
    }

    pub fn delete_network_profile(&self, profile_id: &str) -> StorageResult<()> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM network_profiles WHERE id = ?1", params![profile_id])?;
        let active_count: i64 =
            tx.query_row("SELECT COUNT(*) FROM network_profiles WHERE is_active = 1", [], |r| r.get(0))?;
        if active_count == 0 {
            tx.execute(
                "UPDATE network_profiles SET is_active = 1
                 WHERE id = (SELECT id FROM network_profiles LIMIT 1)",
                [],
            )?;
        }
        tx.commit()?;
        drop(conn);
        self.ensure_default_network_profile()?;
        Ok(())
    }

    // ---- Call History ----

    pub fn record_call_log(&self, entry: &CallLogRecord) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "INSERT OR REPLACE INTO call_history
             (call_id, peer_id, outgoing, with_video, started_at_ms, duration_secs, outcome)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![
                entry.call_id,
                entry.peer_id,
                i32::from(entry.outgoing),
                i32::from(entry.with_video),
                entry.started_at_ms,
                entry.duration_secs as i64,
                entry.outcome
            ],
        )?;
        Ok(())
    }

    pub fn list_call_history(&self, limit: usize) -> StorageResult<Vec<CallLogRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT call_id, peer_id, outgoing, with_video, started_at_ms, duration_secs, outcome
             FROM call_history ORDER BY started_at_ms DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64], |r| {
            Ok(CallLogRecord {
                call_id: r.get(0)?,
                peer_id: r.get(1)?,
                outgoing: r.get::<_, i32>(2)? != 0,
                with_video: r.get::<_, i32>(3)? != 0,
                started_at_ms: r.get(4)?,
                duration_secs: r.get::<_, i64>(5)?.max(0) as u64,
                outcome: r.get(6)?,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    // ---- End-to-End Encrypted Chat Messages ----

    pub fn insert_chat_message(&self, msg: &ChatMessageRecord) -> StorageResult<bool> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let affected = conn.execute(
            "INSERT OR IGNORE INTO chat_messages
             (message_id, peer_id, outgoing, text_utf8, sent_at_ms, delivery_state, read_at_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![
                msg.message_id,
                msg.peer_id,
                i32::from(msg.outgoing),
                msg.text_utf8,
                msg.sent_at_ms,
                msg.delivery_state.as_str(),
                msg.read_at_ms
            ],
        )?;
        Ok(affected > 0)
    }

    pub fn insert_chat_attachment(&self, att: &ChatAttachmentRecord) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "INSERT OR REPLACE INTO chat_attachments
             (message_id, file_name, mime_type, size_bytes, duration_ms, data)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![
                att.message_id,
                att.file_name,
                att.mime_type,
                att.size_bytes as i64,
                att.voice_duration_ms.unwrap_or(0) as i64,
                att.data
            ],
        )?;
        Ok(())
    }

    pub fn get_chat_attachment(&self, message_id: &str) -> StorageResult<Option<ChatAttachmentRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let row = conn
            .query_row(
                "SELECT message_id, file_name, mime_type, size_bytes, duration_ms, data
                 FROM chat_attachments WHERE message_id = ?1",
                params![message_id],
                |r| {
                    let dur: i64 = r.get(4)?;
                    Ok(ChatAttachmentRecord {
                        message_id: r.get(0)?,
                        file_name: r.get(1)?,
                        mime_type: r.get(2)?,
                        size_bytes: r.get::<_, i64>(3)?.max(0) as u64,
                        voice_duration_ms: if dur > 0 { Some(dur as u32) } else { None },
                        data: r.get(5)?,
                    })
                },
            )
            .optional()?;
        Ok(row)
    }

    pub fn update_chat_delivery_state(
        &self,
        message_id: &str,
        state: ChatDeliveryState,
    ) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE chat_messages SET delivery_state = ?1 WHERE message_id = ?2",
            params![state.as_str(), message_id],
        )?;
        Ok(())
    }

    pub fn get_chat_message(&self, message_id: &str) -> StorageResult<Option<ChatMessageRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let row = conn
            .query_row(
                "SELECT m.message_id, m.peer_id, m.outgoing, m.text_utf8, m.sent_at_ms,
                        m.delivery_state, m.read_at_ms,
                        COALESCE(a.file_name, ft.file_name),
                        COALESCE(a.mime_type, ft.mime_type),
                        COALESCE(a.size_bytes, ft.total_bytes),
                        a.duration_ms,
                        ft.transfer_id,
                        ft.status,
                        ft.preview_jpeg
                 FROM chat_messages m
                 LEFT JOIN chat_attachments a ON a.message_id = m.message_id
                 LEFT JOIN file_transfers ft ON ft.message_id = m.message_id
                 WHERE m.message_id = ?1",
                params![message_id],
                row_to_chat_message,
            )
            .optional()?;
        Ok(row)
    }

    /// Returns the most recent `limit` messages with `peer_id`, ordered oldest-to-newest for display.
    pub fn list_chat_messages(
        &self,
        peer_id: &str,
        limit: usize,
    ) -> StorageResult<Vec<ChatMessageRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT message_id, peer_id, outgoing, text_utf8, sent_at_ms, delivery_state,
                    read_at_ms, file_name, mime_type, size_bytes, duration_ms,
                    transfer_id, transfer_status, preview_jpeg
             FROM (
                 SELECT m.message_id, m.peer_id, m.outgoing, m.text_utf8, m.sent_at_ms,
                        m.delivery_state, m.read_at_ms,
                        COALESCE(a.file_name, ft.file_name) AS file_name,
                        COALESCE(a.mime_type, ft.mime_type) AS mime_type,
                        COALESCE(a.size_bytes, ft.total_bytes) AS size_bytes,
                        a.duration_ms,
                        ft.transfer_id,
                        ft.status AS transfer_status,
                        ft.preview_jpeg
                 FROM chat_messages m
                 LEFT JOIN chat_attachments a ON a.message_id = m.message_id
                 LEFT JOIN file_transfers ft ON ft.message_id = m.message_id
                 WHERE m.peer_id = ?1
                 ORDER BY m.sent_at_ms DESC, m.rowid DESC
                 LIMIT ?2
             )
             ORDER BY sent_at_ms ASC",
        )?;
        let rows = stmt.query_map(params![peer_id, limit as i64], row_to_chat_message)?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn mark_chat_read(&self, peer_id: &str, read_at_ms: i64) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE chat_messages
             SET read_at_ms = ?1
             WHERE peer_id = ?2 AND outgoing = 0 AND read_at_ms IS NULL",
            params![read_at_ms, peer_id],
        )?;
        Ok(())
    }

    pub fn list_chat_summaries(&self) -> StorageResult<Vec<ChatThreadSummary>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT m.peer_id,
                    m.text_utf8,
                    m.sent_at_ms,
                    (SELECT COUNT(*)
                     FROM chat_messages u
                     WHERE u.peer_id = m.peer_id AND u.outgoing = 0 AND u.read_at_ms IS NULL) AS unread_count,
                    COALESCE(a.file_name, ft.file_name),
                    COALESCE(a.mime_type, ft.mime_type),
                    a.duration_ms
             FROM chat_messages m
             INNER JOIN (
                 SELECT peer_id, MAX(rowid) AS max_rowid
                 FROM chat_messages
                 GROUP BY peer_id
             ) latest ON latest.peer_id = m.peer_id AND latest.max_rowid = m.rowid
             LEFT JOIN chat_attachments a ON a.message_id = m.message_id
             LEFT JOIN file_transfers ft ON ft.message_id = m.message_id
             ORDER BY m.sent_at_ms DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            let text: String = r.get(1)?;
            let att_name: Option<String> = r.get(4)?;
            let att_mime: Option<String> = r.get(5)?;
            let dur_opt: Option<i64> = r.get(6)?;
            let dur = dur_opt.and_then(|d| if d > 0 { Some(d as u32) } else { None });
            let preview = format_message_preview(
                &text,
                att_name.as_deref(),
                att_mime.as_deref(),
                dur,
            );
            Ok(ChatThreadSummary {
                peer_id: r.get(0)?,
                last_message: preview,
                last_message_at_ms: r.get(2)?,
                unread_count: r.get::<_, i64>(3)?.max(0) as u32,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    // ---- Serverless E2EE Group Chat Storage ----

    pub fn upsert_group(
        &self,
        group_id: &str,
        name: &str,
        member_peer_ids: &[String],
        now_ms: i64,
    ) -> StorageResult<()> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        let exists: bool = tx
            .query_row(
                "SELECT 1 FROM chat_groups WHERE group_id = ?1",
                params![group_id],
                |_| Ok(true),
            )
            .optional()?
            .unwrap_or(false);
        if exists {
            if !name.trim().is_empty() {
                tx.execute(
                    "UPDATE chat_groups SET name = ?1, updated_at_ms = ?2 WHERE group_id = ?3",
                    params![name.trim(), now_ms, group_id],
                )?;
            } else {
                tx.execute(
                    "UPDATE chat_groups SET updated_at_ms = ?1 WHERE group_id = ?2",
                    params![now_ms, group_id],
                )?;
            }
        } else {
            let final_name = if name.trim().is_empty() {
                "Encrypted Group"
            } else {
                name.trim()
            };
            tx.execute(
                "INSERT INTO chat_groups (group_id, name, created_at_ms, updated_at_ms)
                 VALUES (?1, ?2, ?3, ?4)",
                params![group_id, final_name, now_ms, now_ms],
            )?;
        }
        for peer_id in member_peer_ids {
            let trimmed = peer_id.trim();
            if !trimmed.is_empty() {
                tx.execute(
                    "INSERT OR IGNORE INTO chat_group_members (group_id, peer_id, added_at_ms)
                     VALUES (?1, ?2, ?3)",
                    params![group_id, trimmed, now_ms],
                )?;
            }
        }
        tx.commit()?;
        Ok(())
    }

    pub fn rename_group(&self, group_id: &str, new_name: &str, now_ms: i64) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE chat_groups SET name = ?1, updated_at_ms = ?2 WHERE group_id = ?3",
            params![new_name.trim(), now_ms, group_id],
        )?;
        Ok(())
    }

    pub fn add_group_member(
        &self,
        group_id: &str,
        peer_id: &str,
        now_ms: i64,
    ) -> StorageResult<()> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        tx.execute(
            "INSERT OR IGNORE INTO chat_group_members (group_id, peer_id, added_at_ms)
             VALUES (?1, ?2, ?3)",
            params![group_id, peer_id.trim(), now_ms],
        )?;
        tx.execute(
            "UPDATE chat_groups SET updated_at_ms = ?1 WHERE group_id = ?2",
            params![now_ms, group_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn remove_group_member(
        &self,
        group_id: &str,
        peer_id: &str,
        now_ms: i64,
    ) -> StorageResult<()> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        tx.execute(
            "DELETE FROM chat_group_members WHERE group_id = ?1 AND peer_id = ?2",
            params![group_id, peer_id],
        )?;
        tx.execute(
            "UPDATE chat_groups SET updated_at_ms = ?1 WHERE group_id = ?2",
            params![now_ms, group_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn delete_group(&self, group_id: &str) -> StorageResult<()> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        tx.execute(
            "DELETE FROM group_attachments
             WHERE message_id IN (SELECT message_id FROM group_messages WHERE group_id = ?1)",
            params![group_id],
        )?;
        tx.execute(
            "DELETE FROM pending_deliveries WHERE group_id = ?1",
            params![group_id],
        )?;
        tx.execute("DELETE FROM chat_groups WHERE group_id = ?1", params![group_id])?;
        tx.commit()?;
        Ok(())
    }

    pub fn get_group(&self, group_id: &str) -> StorageResult<Option<GroupChatRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        load_group_record_locked(&conn, group_id)
    }

    pub fn list_groups(&self) -> StorageResult<Vec<GroupChatRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT group_id FROM chat_groups ORDER BY updated_at_ms DESC",
        )?;
        let ids: Vec<String> = stmt
            .query_map([], |r| r.get(0))?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        drop(stmt);

        let mut groups = Vec::with_capacity(ids.len());
        for gid in ids {
            if let Some(rec) = load_group_record_locked(&conn, &gid)? {
                groups.push(rec);
            }
        }
        groups.sort_by(|a, b| {
            let ta = a.last_message_at_ms.max(a.updated_at_ms);
            let tb = b.last_message_at_ms.max(b.updated_at_ms);
            tb.cmp(&ta)
        });
        Ok(groups)
    }

    pub fn insert_group_message(&self, msg: &GroupMessageRecord) -> StorageResult<bool> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let tx = conn.transaction()?;
        let affected = tx.execute(
            "INSERT OR IGNORE INTO group_messages
             (message_id, group_id, sender_peer_id, sender_alias, outgoing, text_utf8,
              sent_at_ms, delivery_state, read_at_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
            params![
                msg.message_id,
                msg.group_id,
                msg.sender_peer_id,
                msg.sender_alias,
                i32::from(msg.outgoing),
                msg.text_utf8,
                msg.sent_at_ms,
                msg.delivery_state.as_str(),
                msg.read_at_ms,
            ],
        )?;
        if affected > 0 {
            tx.execute(
                "UPDATE chat_groups SET updated_at_ms = MAX(updated_at_ms, ?1) WHERE group_id = ?2",
                params![msg.sent_at_ms, msg.group_id],
            )?;
        }
        tx.commit()?;
        Ok(affected > 0)
    }

    pub fn insert_group_attachment(&self, att: &ChatAttachmentRecord) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "INSERT OR REPLACE INTO group_attachments
             (message_id, file_name, mime_type, size_bytes, duration_ms, data)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![
                att.message_id,
                att.file_name,
                att.mime_type,
                att.size_bytes as i64,
                att.voice_duration_ms.unwrap_or(0) as i64,
                att.data,
            ],
        )?;
        Ok(())
    }

    pub fn get_group_attachment(&self, message_id: &str) -> StorageResult<Option<ChatAttachmentRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let row = conn
            .query_row(
                "SELECT message_id, file_name, mime_type, size_bytes, duration_ms, data
                 FROM group_attachments WHERE message_id = ?1",
                params![message_id],
                |r| {
                    let dur: i64 = r.get(4)?;
                    Ok(ChatAttachmentRecord {
                        message_id: r.get(0)?,
                        file_name: r.get(1)?,
                        mime_type: r.get(2)?,
                        size_bytes: r.get::<_, i64>(3)?.max(0) as u64,
                        voice_duration_ms: if dur > 0 { Some(dur as u32) } else { None },
                        data: r.get(5)?,
                    })
                },
            )
            .optional()?;
        Ok(row)
    }

    pub fn get_group_message(&self, message_id: &str) -> StorageResult<Option<GroupMessageRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let row = conn
            .query_row(
                "SELECT m.message_id, m.group_id, m.sender_peer_id, m.sender_alias, m.outgoing,
                        m.text_utf8, m.sent_at_ms, m.delivery_state, m.read_at_ms,
                        COALESCE(a.file_name, ft.file_name),
                        COALESCE(a.mime_type, ft.mime_type),
                        COALESCE(a.size_bytes, ft.total_bytes),
                        a.duration_ms,
                        ft.transfer_id,
                        ft.status,
                        ft.preview_jpeg
                 FROM group_messages m
                 LEFT JOIN group_attachments a ON a.message_id = m.message_id
                 LEFT JOIN file_transfers ft ON ft.message_id = m.message_id
                 WHERE m.message_id = ?1",
                params![message_id],
                row_to_group_message,
            )
            .optional()?;
        Ok(row)
    }

    pub fn update_group_delivery_state(
        &self,
        message_id: &str,
        state: ChatDeliveryState,
    ) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE group_messages SET delivery_state = ?1 WHERE message_id = ?2",
            params![state.as_str(), message_id],
        )?;
        Ok(())
    }

    pub fn list_group_messages(
        &self,
        group_id: &str,
        limit: usize,
    ) -> StorageResult<Vec<GroupMessageRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT message_id, group_id, sender_peer_id, sender_alias, outgoing, text_utf8,
                    sent_at_ms, delivery_state, read_at_ms, file_name, mime_type, size_bytes,
                    duration_ms, transfer_id, transfer_status, preview_jpeg
             FROM (
                 SELECT m.message_id, m.group_id, m.sender_peer_id, m.sender_alias, m.outgoing,
                        m.text_utf8, m.sent_at_ms, m.delivery_state, m.read_at_ms,
                        COALESCE(a.file_name, ft.file_name) AS file_name,
                        COALESCE(a.mime_type, ft.mime_type) AS mime_type,
                        COALESCE(a.size_bytes, ft.total_bytes) AS size_bytes,
                        a.duration_ms,
                        ft.transfer_id,
                        ft.status AS transfer_status,
                        ft.preview_jpeg
                 FROM group_messages m
                 LEFT JOIN group_attachments a ON a.message_id = m.message_id
                 LEFT JOIN file_transfers ft ON ft.message_id = m.message_id
                 WHERE m.group_id = ?1
                 ORDER BY m.sent_at_ms DESC, m.rowid DESC
                 LIMIT ?2
             )
             ORDER BY sent_at_ms ASC",
        )?;
        let rows = stmt.query_map(params![group_id, limit as i64], row_to_group_message)?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn mark_group_read(&self, group_id: &str, read_at_ms: i64) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE group_messages
             SET read_at_ms = ?1
             WHERE group_id = ?2 AND outgoing = 0 AND read_at_ms IS NULL",
            params![read_at_ms, group_id],
        )?;
        Ok(())
    }

    // ---- Asynchronous Offline Pending Delivery Queue ----

    pub fn enqueue_pending_delivery(
        &self,
        target_peer_id: &str,
        message_id: &str,
        group_id: Option<&str>,
        created_at_ms: i64,
    ) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let queue_id = format!("{target_peer_id}:{message_id}");
        conn.execute(
            "INSERT OR IGNORE INTO pending_deliveries
             (queue_id, target_peer_id, message_id, group_id, created_at_ms)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![queue_id, target_peer_id, message_id, group_id, created_at_ms],
        )?;
        Ok(())
    }

    pub fn list_pending_deliveries_for_peer(
        &self,
        target_peer_id: &str,
    ) -> StorageResult<Vec<PendingDeliveryRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT queue_id, target_peer_id, message_id, group_id, created_at_ms
             FROM pending_deliveries
             WHERE target_peer_id = ?1
             ORDER BY created_at_ms ASC",
        )?;
        let rows = stmt.query_map(params![target_peer_id], |r| {
            Ok(PendingDeliveryRecord {
                queue_id: r.get(0)?,
                target_peer_id: r.get(1)?,
                message_id: r.get(2)?,
                group_id: r.get(3)?,
                created_at_ms: r.get(4)?,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn list_all_pending_target_peers(&self) -> StorageResult<Vec<String>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let mut stmt = conn.prepare(
            "SELECT DISTINCT target_peer_id FROM pending_deliveries ORDER BY created_at_ms ASC",
        )?;
        let rows = stmt.query_map([], |r| r.get(0))?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn remove_pending_delivery(
        &self,
        target_peer_id: &str,
        message_id: &str,
    ) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "DELETE FROM pending_deliveries WHERE target_peer_id = ?1 AND message_id = ?2",
            params![target_peer_id, message_id],
        )?;
        Ok(())
    }

    pub fn count_pending_deliveries_for_message(&self, message_id: &str) -> StorageResult<u32> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let count: i64 = conn.query_row(
            "SELECT COUNT(*) FROM pending_deliveries WHERE message_id = ?1",
            params![message_id],
            |r| r.get(0),
        )?;
        Ok(count.max(0) as u32)
    }

    // ---- Chunked E2EE File Transfers ----

    pub fn upsert_file_transfer(&self, ft: &FileTransferRecord) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "INSERT OR REPLACE INTO file_transfers
             (transfer_id, message_id, peer_id, group_id, outgoing, file_name, mime_type,
              total_bytes, chunk_size, total_chunks, completed_chunks,
              file_key, file_nonce, file_sha256, preview_jpeg, status, created_at_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17)",
            params![
                ft.transfer_id,
                ft.message_id,
                ft.peer_id,
                ft.group_id,
                if ft.outgoing { 1 } else { 0 },
                ft.file_name,
                ft.mime_type,
                ft.total_bytes as i64,
                ft.chunk_size as i64,
                ft.total_chunks as i64,
                ft.completed_chunks as i64,
                ft.file_key.as_slice(),
                ft.file_nonce.as_slice(),
                ft.file_sha256.as_slice(),
                ft.preview_jpeg.as_deref(),
                ft.status.as_str(),
                ft.created_at_ms,
            ],
        )?;
        Ok(())
    }

    pub fn get_file_transfer(&self, transfer_id: &str) -> StorageResult<Option<FileTransferRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.query_row(
            "SELECT transfer_id, message_id, peer_id, group_id, outgoing, file_name, mime_type,
                    total_bytes, chunk_size, total_chunks, completed_chunks,
                    file_key, file_nonce, file_sha256, preview_jpeg, status, created_at_ms
             FROM file_transfers WHERE transfer_id = ?1",
            params![transfer_id],
            row_to_file_transfer,
        )
        .optional()
        .map_err(Into::into)
    }

    pub fn get_file_transfer_by_message(
        &self,
        message_id: &str,
    ) -> StorageResult<Option<FileTransferRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.query_row(
            "SELECT transfer_id, message_id, peer_id, group_id, outgoing, file_name, mime_type,
                    total_bytes, chunk_size, total_chunks, completed_chunks,
                    file_key, file_nonce, file_sha256, preview_jpeg, status, created_at_ms
             FROM file_transfers WHERE message_id = ?1",
            params![message_id],
            row_to_file_transfer,
        )
        .optional()
        .map_err(Into::into)
    }

    pub fn update_file_transfer_progress(
        &self,
        transfer_id: &str,
        completed_chunks: u32,
        status: FileTransferStatus,
    ) -> StorageResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.execute(
            "UPDATE file_transfers
             SET completed_chunks = ?1, status = ?2
             WHERE transfer_id = ?3",
            params![completed_chunks as i64, status.as_str(), transfer_id],
        )?;
        Ok(())
    }
}

fn load_group_record_locked(
    conn: &Connection,
    group_id: &str,
) -> StorageResult<Option<GroupChatRecord>> {
    let base: Option<(String, i64, i64)> = conn
        .query_row(
            "SELECT name, created_at_ms, updated_at_ms FROM chat_groups WHERE group_id = ?1",
            params![group_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()?;
    let Some((name, created_at_ms, updated_at_ms)) = base else {
        return Ok(None);
    };

    let mut m_stmt = conn.prepare(
        "SELECT peer_id FROM chat_group_members WHERE group_id = ?1 ORDER BY added_at_ms ASC",
    )?;
    let member_peer_ids: Vec<String> = m_stmt
        .query_map(params![group_id], |r| r.get(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;

    let unread_count: i64 = conn.query_row(
        "SELECT COUNT(*) FROM group_messages
         WHERE group_id = ?1 AND outgoing = 0 AND read_at_ms IS NULL",
        params![group_id],
        |r| r.get(0),
    )?;

    struct LatestGroupRow {
        sender: String,
        text: String,
        ts: i64,
        att_name: Option<String>,
        att_mime: Option<String>,
        dur_opt: Option<i64>,
    }

    let latest: Option<LatestGroupRow> = conn
        .query_row(
            "SELECT m.sender_alias, m.text_utf8, m.sent_at_ms,
                    COALESCE(a.file_name, ft.file_name),
                    COALESCE(a.mime_type, ft.mime_type),
                    a.duration_ms
             FROM group_messages m
             LEFT JOIN group_attachments a ON a.message_id = m.message_id
             LEFT JOIN file_transfers ft ON ft.message_id = m.message_id
             WHERE m.group_id = ?1
             ORDER BY m.sent_at_ms DESC, m.rowid DESC
             LIMIT 1",
            params![group_id],
            |r| {
                Ok(LatestGroupRow {
                    sender: r.get(0)?,
                    text: r.get(1)?,
                    ts: r.get(2)?,
                    att_name: r.get(3)?,
                    att_mime: r.get(4)?,
                    dur_opt: r.get(5)?,
                })
            },
        )
        .optional()?;

    let (last_message, last_message_at_ms) = match latest {
        Some(row) => {
            let dur = row
                .dur_opt
                .and_then(|d| if d > 0 { Some(d as u32) } else { None });
            let body = format_message_preview(
                &row.text,
                row.att_name.as_deref(),
                row.att_mime.as_deref(),
                dur,
            );
            let preview = if row.sender.is_empty() || body.is_empty() {
                body
            } else {
                format!("{}: {body}", row.sender)
            };
            (preview, row.ts)
        }
        None => (String::new(), updated_at_ms),
    };

    Ok(Some(GroupChatRecord {
        group_id: group_id.to_string(),
        name,
        member_peer_ids,
        created_at_ms,
        updated_at_ms,
        last_message,
        last_message_at_ms,
        unread_count: unread_count.max(0) as u32,
    }))
}

fn format_message_preview(
    text: &str,
    att_name: Option<&str>,
    att_mime: Option<&str>,
    voice_duration_ms: Option<u32>,
) -> String {
    if !text.is_empty() {
        return text.to_string();
    }
    if let Some(mime) = att_mime {
        if mime.starts_with("audio/") {
            return match voice_duration_ms {
                Some(ms) if ms > 0 => {
                    let secs = (ms + 500) / 1000;
                    format!("🎙️ Voice note ({}:{:02})", secs / 60, secs % 60)
                }
                _ => "🎙️ Voice note".to_string(),
            };
        }
        if mime.starts_with("image/") {
            return "📷 Photo".to_string();
        }
    }
    if let Some(name) = att_name {
        format!("📎 {name}")
    } else {
        String::new()
    }
}

fn row_to_chat_message(r: &rusqlite::Row<'_>) -> rusqlite::Result<ChatMessageRecord> {
    let state_str: String = r.get(5)?;
    let size_opt: Option<i64> = r.get(9)?;
    let dur_opt: Option<i64> = r.get(10)?;
    Ok(ChatMessageRecord {
        message_id: r.get(0)?,
        peer_id: r.get(1)?,
        outgoing: r.get::<_, i32>(2)? != 0,
        text_utf8: r.get(3)?,
        sent_at_ms: r.get(4)?,
        delivery_state: ChatDeliveryState::from_db(&state_str),
        read_at_ms: r.get(6)?,
        attachment_name: r.get(7)?,
        attachment_mime: r.get(8)?,
        attachment_size: size_opt.map(|s| s.max(0) as u64),
        voice_duration_ms: dur_opt.and_then(|d| if d > 0 { Some(d as u32) } else { None }),
        file_transfer_id: r.get(11)?,
        file_transfer_status: r.get(12)?,
        file_preview_jpeg: r.get(13)?,
    })
}

fn row_to_group_message(r: &rusqlite::Row<'_>) -> rusqlite::Result<GroupMessageRecord> {
    let state_str: String = r.get(7)?;
    let size_opt: Option<i64> = r.get(11)?;
    let dur_opt: Option<i64> = r.get(12)?;
    Ok(GroupMessageRecord {
        message_id: r.get(0)?,
        group_id: r.get(1)?,
        sender_peer_id: r.get(2)?,
        sender_alias: r.get(3)?,
        outgoing: r.get::<_, i32>(4)? != 0,
        text_utf8: r.get(5)?,
        sent_at_ms: r.get(6)?,
        delivery_state: ChatDeliveryState::from_db(&state_str),
        read_at_ms: r.get(8)?,
        attachment_name: r.get(9)?,
        attachment_mime: r.get(10)?,
        attachment_size: size_opt.map(|s| s.max(0) as u64),
        voice_duration_ms: dur_opt.and_then(|d| if d > 0 { Some(d as u32) } else { None }),
        file_transfer_id: r.get(13)?,
        file_transfer_status: r.get(14)?,
        file_preview_jpeg: r.get(15)?,
    })
}

fn row_to_file_transfer(r: &rusqlite::Row<'_>) -> rusqlite::Result<FileTransferRecord> {
    let key_vec: Vec<u8> = r.get(11)?;
    let mut file_key = [0u8; 32];
    if key_vec.len() == 32 {
        file_key.copy_from_slice(&key_vec);
    }
    let nonce_vec: Vec<u8> = r.get(12)?;
    let mut file_nonce = [0u8; 12];
    if nonce_vec.len() == 12 {
        file_nonce.copy_from_slice(&nonce_vec);
    }
    let sha_vec: Vec<u8> = r.get(13)?;
    let mut file_sha256 = [0u8; 32];
    if sha_vec.len() == 32 {
        file_sha256.copy_from_slice(&sha_vec);
    }
    let status_str: String = r.get(15)?;
    Ok(FileTransferRecord {
        transfer_id: r.get(0)?,
        message_id: r.get(1)?,
        peer_id: r.get(2)?,
        group_id: r.get(3)?,
        outgoing: r.get::<_, i32>(4)? != 0,
        file_name: r.get(5)?,
        mime_type: r.get(6)?,
        total_bytes: r.get::<_, i64>(7)?.max(0) as u64,
        chunk_size: r.get::<_, i64>(8)?.max(1) as u32,
        total_chunks: r.get::<_, i64>(9)?.max(0) as u32,
        completed_chunks: r.get::<_, i64>(10)?.max(0) as u32,
        file_key,
        file_nonce,
        file_sha256,
        preview_jpeg: r.get(14)?,
        status: FileTransferStatus::from_db(&status_str),
        created_at_ms: r.get(16)?,
    })
}

fn row_to_contact(r: &rusqlite::Row<'_>) -> rusqlite::Result<ContactRecord> {
    let ep_vec: Vec<u8> = r.get(5)?;
    let mut iroh_endpoint_id = [0u8; 32];
    if ep_vec.len() == 32 {
        iroh_endpoint_id.copy_from_slice(&ep_vec);
    }
    let trust_str: String = r.get(6)?;
    let hints_json: String = r.get(7)?;
    let relay_hints: Vec<String> = serde_json::from_str(&hints_json).unwrap_or_default();
    let tag_vec: Vec<u8> = r.get(8)?;
    let mut pair_tag_secret = [0u8; 32];
    if tag_vec.len() == 32 {
        pair_tag_secret.copy_from_slice(&tag_vec);
    }

    Ok(ContactRecord {
        peer_id: r.get(0)?,
        alias: r.get(1)?,
        identity_key: r.get(2)?,
        registration_id: r.get(3)?,
        device_id: r.get(4)?,
        iroh_endpoint_id,
        trust_state: TrustState::from_db(&trust_str),
        relay_hints,
        pair_tag_secret,
        created_at_ms: r.get(9)?,
        last_verified_at_ms: r.get(10)?,
        preferred_photo_quality: r.get::<_, i64>(11).unwrap_or(0).max(0) as u32,
    })
}
