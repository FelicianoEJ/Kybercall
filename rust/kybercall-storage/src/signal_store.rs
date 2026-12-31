use std::sync::{Arc, Mutex};

use async_trait::async_trait;
use libsignal_protocol::{
    Direction, GenericSignedPreKey, IdentityChange, IdentityKey, IdentityKeyPair,
    IdentityKeyStore, KyberPreKeyId, KyberPreKeyRecord, KyberPreKeyStore, PreKeyId, PreKeyRecord,
    PreKeyStore, ProtocolAddress, PublicKey, SessionRecord, SessionStore, SignalProtocolError,
    SignedPreKeyId, SignedPreKeyRecord, SignedPreKeyStore,
};
use rusqlite::{Connection, OptionalExtension, params};

type SignalResult<T> = std::result::Result<T, SignalProtocolError>;

#[derive(Debug)]
struct SqlCallbackError(String);

impl std::fmt::Display for SqlCallbackError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for SqlCallbackError {}

/// Split store handles sharing one encrypted SQLCipher connection so `libsignal-protocol`
/// functions (`message_encrypt`, `message_decrypt`, `process_prekey_bundle`) can borrow
/// each trait object simultaneously without Rust borrow-checker contention.
#[derive(Clone)]
pub struct SignalStoreHandles {
    pub identity: SqlIdentityStore,
    pub session: SqlSessionStore,
    pub pre_key: SqlPreKeyStore,
    pub signed_pre_key: SqlSignedPreKeyStore,
    pub kyber_pre_key: SqlKyberPreKeyStore,
}

impl SignalStoreHandles {
    pub(crate) fn new(conn: Arc<Mutex<Connection>>) -> Self {
        Self {
            identity: SqlIdentityStore { conn: conn.clone() },
            session: SqlSessionStore { conn: conn.clone() },
            pre_key: SqlPreKeyStore { conn: conn.clone() },
            signed_pre_key: SqlSignedPreKeyStore { conn: conn.clone() },
            kyber_pre_key: SqlKyberPreKeyStore { conn },
        }
    }
}

fn db_err(op: &'static str, err: impl std::fmt::Display) -> SignalProtocolError {
    SignalProtocolError::ApplicationCallbackError(op, Box::new(SqlCallbackError(err.to_string())))
}

#[derive(Clone)]
pub struct SqlIdentityStore {
    conn: Arc<Mutex<Connection>>,
}

#[async_trait(?Send)]
impl IdentityKeyStore for SqlIdentityStore {
    async fn get_identity_key_pair(&self) -> SignalResult<IdentityKeyPair> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let bytes: Vec<u8> = conn
            .query_row(
                "SELECT identity_key_pair FROM local_device WHERE id = 1",
                [],
                |r| r.get(0),
            )
            .map_err(|e| db_err("get_identity_key_pair", e))?;
        IdentityKeyPair::try_from(bytes.as_slice())
    }

    async fn get_local_registration_id(&self) -> SignalResult<u32> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        conn.query_row(
            "SELECT registration_id FROM local_device WHERE id = 1",
            [],
            |r| r.get(0),
        )
        .map_err(|e| db_err("get_local_registration_id", e))
    }

    async fn save_identity(
        &mut self,
        address: &ProtocolAddress,
        identity: &IdentityKey,
    ) -> SignalResult<IdentityChange> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let dev: u32 = u8::from(address.device_id()).into();
        let existing: Option<Vec<u8>> = conn
            .query_row(
                "SELECT identity_key FROM signal_identities WHERE address_name = ?1 AND device_id = ?2",
                params![address.name(), dev],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| db_err("save_identity.select", e))?;

        let new_bytes = identity.serialize();
        let changed = matches!(existing, Some(prev) if prev.as_slice() != new_bytes.as_ref());

        conn.execute(
            "INSERT OR REPLACE INTO signal_identities (address_name, device_id, identity_key, trusted)
             VALUES (?1, ?2, ?3, 1)",
            params![address.name(), dev, new_bytes.as_ref()],
        )
        .map_err(|e| db_err("save_identity.upsert", e))?;

        Ok(IdentityChange::from_changed(changed))
    }

    async fn is_trusted_identity(
        &self,
        address: &ProtocolAddress,
        identity: &IdentityKey,
        _direction: Direction,
    ) -> SignalResult<bool> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let dev: u32 = u8::from(address.device_id()).into();
        let row: Option<(Vec<u8>, i32)> = conn
            .query_row(
                "SELECT identity_key, trusted FROM signal_identities
                 WHERE address_name = ?1 AND device_id = ?2",
                params![address.name(), dev],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()
            .map_err(|e| db_err("is_trusted_identity", e))?;

        match row {
            // Trust-On-First-Use (TOFU) when never seen before.
            None => Ok(true),
            // Strict pin: reject any changed identity key until explicitly re-verified by the user!
            Some((stored_key, trusted)) => {
                Ok(trusted != 0 && stored_key.as_slice() == identity.serialize().as_ref())
            }
        }
    }

    async fn get_identity(&self, address: &ProtocolAddress) -> SignalResult<Option<IdentityKey>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let dev: u32 = u8::from(address.device_id()).into();
        let bytes: Option<Vec<u8>> = conn
            .query_row(
                "SELECT identity_key FROM signal_identities
                 WHERE address_name = ?1 AND device_id = ?2",
                params![address.name(), dev],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| db_err("get_identity", e))?;

        match bytes {
            Some(b) => Ok(Some(IdentityKey::decode(&b)?)),
            None => Ok(None),
        }
    }
}

#[derive(Clone)]
pub struct SqlSessionStore {
    conn: Arc<Mutex<Connection>>,
}

#[async_trait(?Send)]
impl SessionStore for SqlSessionStore {
    async fn load_session(&self, address: &ProtocolAddress) -> SignalResult<Option<SessionRecord>> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let dev: u32 = u8::from(address.device_id()).into();
        let bytes: Option<Vec<u8>> = conn
            .query_row(
                "SELECT session_record FROM signal_sessions WHERE address_name = ?1 AND device_id = ?2",
                params![address.name(), dev],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| db_err("load_session", e))?;

        match bytes {
            Some(b) => Ok(Some(SessionRecord::deserialize(&b)?)),
            None => Ok(None),
        }
    }

    async fn store_session(
        &mut self,
        address: &ProtocolAddress,
        record: &SessionRecord,
    ) -> SignalResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let dev: u32 = u8::from(address.device_id()).into();
        let serialized = record.serialize()?;
        conn.execute(
            "INSERT OR REPLACE INTO signal_sessions (address_name, device_id, session_record)
             VALUES (?1, ?2, ?3)",
            params![address.name(), dev, serialized],
        )
        .map_err(|e| db_err("store_session", e))?;
        Ok(())
    }
}

#[derive(Clone)]
pub struct SqlPreKeyStore {
    conn: Arc<Mutex<Connection>>,
}

#[async_trait(?Send)]
impl PreKeyStore for SqlPreKeyStore {
    async fn get_pre_key(&self, prekey_id: PreKeyId) -> SignalResult<PreKeyRecord> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let id: u32 = prekey_id.into();
        let bytes: Option<Vec<u8>> = conn
            .query_row(
                "SELECT record FROM signal_prekeys WHERE prekey_id = ?1",
                params![id],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| db_err("get_pre_key", e))?;
        match bytes {
            Some(b) => PreKeyRecord::deserialize(&b),
            None => Err(SignalProtocolError::InvalidPreKeyId),
        }
    }

    async fn save_pre_key(&mut self, prekey_id: PreKeyId, record: &PreKeyRecord) -> SignalResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let id: u32 = prekey_id.into();
        conn.execute(
            "INSERT OR REPLACE INTO signal_prekeys (prekey_id, record) VALUES (?1, ?2)",
            params![id, record.serialize()?],
        )
        .map_err(|e| db_err("save_pre_key", e))?;
        Ok(())
    }

    async fn remove_pre_key(&mut self, prekey_id: PreKeyId) -> SignalResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let id: u32 = prekey_id.into();
        conn.execute("DELETE FROM signal_prekeys WHERE prekey_id = ?1", params![id])
            .map_err(|e| db_err("remove_pre_key", e))?;
        Ok(())
    }
}

#[derive(Clone)]
pub struct SqlSignedPreKeyStore {
    conn: Arc<Mutex<Connection>>,
}

#[async_trait(?Send)]
impl SignedPreKeyStore for SqlSignedPreKeyStore {
    async fn get_signed_pre_key(
        &self,
        signed_prekey_id: SignedPreKeyId,
    ) -> SignalResult<SignedPreKeyRecord> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let id: u32 = signed_prekey_id.into();
        let bytes: Option<Vec<u8>> = conn
            .query_row(
                "SELECT record FROM signal_signed_prekeys WHERE signed_prekey_id = ?1",
                params![id],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| db_err("get_signed_pre_key", e))?;
        match bytes {
            Some(b) => SignedPreKeyRecord::deserialize(&b),
            None => Err(SignalProtocolError::InvalidSignedPreKeyId),
        }
    }

    async fn save_signed_pre_key(
        &mut self,
        signed_prekey_id: SignedPreKeyId,
        record: &SignedPreKeyRecord,
    ) -> SignalResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let id: u32 = signed_prekey_id.into();
        conn.execute(
            "INSERT OR REPLACE INTO signal_signed_prekeys (signed_prekey_id, record) VALUES (?1, ?2)",
            params![id, record.serialize()?],
        )
        .map_err(|e| db_err("save_signed_pre_key", e))?;
        Ok(())
    }
}

#[derive(Clone)]
pub struct SqlKyberPreKeyStore {
    conn: Arc<Mutex<Connection>>,
}

#[async_trait(?Send)]
impl KyberPreKeyStore for SqlKyberPreKeyStore {
    async fn get_kyber_pre_key(&self, kyber_prekey_id: KyberPreKeyId) -> SignalResult<KyberPreKeyRecord> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let id: u32 = kyber_prekey_id.into();
        let bytes: Option<Vec<u8>> = conn
            .query_row(
                "SELECT record FROM signal_kyber_prekeys WHERE kyber_prekey_id = ?1",
                params![id],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| db_err("get_kyber_pre_key", e))?;
        match bytes {
            Some(b) => KyberPreKeyRecord::deserialize(&b),
            None => Err(SignalProtocolError::InvalidKyberPreKeyId),
        }
    }

    async fn save_kyber_pre_key(
        &mut self,
        kyber_prekey_id: KyberPreKeyId,
        record: &KyberPreKeyRecord,
    ) -> SignalResult<()> {
        let conn = self.conn.lock().expect("vault mutex poisoned");
        let id: u32 = kyber_prekey_id.into();
        conn.execute(
            "INSERT OR REPLACE INTO signal_kyber_prekeys (kyber_prekey_id, record, is_last_resort)
             VALUES (?1, ?2, 0)",
            params![id, record.serialize()?],
        )
        .map_err(|e| db_err("save_kyber_pre_key", e))?;
        Ok(())
    }

    async fn mark_kyber_pre_key_used(
        &mut self,
        kyber_prekey_id: KyberPreKeyId,
        ec_prekey_id: SignedPreKeyId,
        base_key: &PublicKey,
    ) -> SignalResult<()> {
        let mut conn = self.conn.lock().expect("vault mutex poisoned");
        let id: u32 = kyber_prekey_id.into();
        let spk_id: u32 = ec_prekey_id.into();

        let tx = conn.transaction().map_err(|e| db_err("kyber.tx", e))?;
        let is_last_resort: Option<i32> = tx
            .query_row(
                "SELECT is_last_resort FROM signal_kyber_prekeys WHERE kyber_prekey_id = ?1",
                params![id],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| db_err("kyber.check", e))?;

        let Some(is_last_resort) = is_last_resort else {
            return Err(SignalProtocolError::InvalidKyberPreKeyId);
        };

        if is_last_resort != 0 {
            // Last-resort Kyber prekey: keep key for future PQXDH handshakes, but strictly
            // reject replayed (kyber_id, signed_prekey_id, base_key) tuples.
            let inserted = tx
                .execute(
                    "INSERT OR IGNORE INTO signal_kyber_used_base_keys
                     (kyber_prekey_id, signed_prekey_id, base_key) VALUES (?1, ?2, ?3)",
                    params![id, spk_id, base_key.serialize().as_ref()],
                )
                .map_err(|e| db_err("kyber.replay_insert", e))?;
            if inserted == 0 {
                return Err(SignalProtocolError::InvalidMessage(
                    libsignal_protocol::CiphertextMessageType::PreKey,
                    "replayed last-resort Kyber prekey base key".to_string(),
                ));
            }
        } else {
            // One-time Kyber prekey: consume immediately.
            tx.execute(
                "DELETE FROM signal_kyber_prekeys WHERE kyber_prekey_id = ?1",
                params![id],
            )
            .map_err(|e| db_err("kyber.delete", e))?;
        }
        tx.commit().map_err(|e| db_err("kyber.commit", e))?;
        Ok(())
    }
}
