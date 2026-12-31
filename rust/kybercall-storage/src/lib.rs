//! Encrypted SQLCipher storage implementing `libsignal-protocol` stores, contacts,
//! call logs, and runtime-extensible network profiles.

pub mod error;
pub mod models;
pub mod signal_store;
pub mod sqlcipher_provider;
pub mod vault;

pub use error::{StorageError, StorageResult};
pub use models::{
    CallLogRecord, ChatAttachmentRecord, ChatDeliveryState, ChatMessageRecord, ChatThreadSummary,
    ContactRecord, DiscoveryConfig, FileTransferRecord, FileTransferStatus, GroupChatRecord,
    GroupMessageRecord, HttpHeaderEntry, IrohRelayPolicy, LocalDeviceRecord, NetworkProfile,
    PendingDeliveryRecord, RelayAuthMode, RelayServer, SignalingBackendKind, SignalingEndpoint,
    TrustState,
};
pub use signal_store::SignalStoreHandles;
pub use vault::KybercallVault;

pub const SCHEMA_VERSION: u32 = 1;

#[cfg(test)]
mod tests {
    use std::time::SystemTime;

    use libsignal_protocol::{
        CiphertextMessage, CiphertextMessageType, GenericSignedPreKey, IdentityKeyStore,
        PreKeySignalMessage, SignalProtocolError, message_decrypt, message_encrypt,
        process_prekey_bundle,
    };
    use rand::{TryRngCore, rngs::OsRng};
    use kybercall_crypto::{
        DEFAULT_DEVICE_ID, build_pre_key_bundle, generate_local_identity,
        protocol_address_for_identity,
    };

    use super::*;

    #[test]
    fn sqlcipher_rejects_wrong_key_and_persists_across_reopen() {
        let dir = std::env::temp_dir().join(format!("kybercall-vault-test-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).expect("mkdir");
        let db_path = dir.join("vault.db");

        let key = [0x11u8; 32];
        let wrong_key = [0x22u8; 32];

        {
            let vault = KybercallVault::open(&db_path, &key).expect("open vault");
            let generated = generate_local_identity(4).expect("gen identity");
            vault
                .initialize_local_device("Alice", [0xAA; 32], &generated)
                .expect("init");
        }

        // Wrong key must fail fast at unlock
        assert!(matches!(
            KybercallVault::open(&db_path, &wrong_key),
            Err(StorageError::VaultUnlockFailed)
        ));

        // Correct key reopens and reads persisted identity
        let reopened = KybercallVault::open(&db_path, &key).expect("reopen vault");
        let local = reopened
            .load_local_device()
            .expect("load")
            .expect("device present");
        assert_eq!(local.display_name, "Alice");
        assert_eq!(local.iroh_secret_key, [0xAA; 32]);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn full_pqxdh_double_ratchet_and_identity_change_blocking_over_sqlcipher() {
        let alice_vault = KybercallVault::open_in_memory(&[0x01; 32]).expect("alice vault");
        let bob_vault = KybercallVault::open_in_memory(&[0x02; 32]).expect("bob vault");

        let alice_gen = generate_local_identity(3).expect("alice gen");
        let bob_gen = generate_local_identity(3).expect("bob gen");

        alice_vault
            .initialize_local_device("Alice", [0x10; 32], &alice_gen)
            .expect("init alice");
        bob_vault
            .initialize_local_device("Bob", [0x20; 32], &bob_gen)
            .expect("init bob");

        let alice_addr =
            protocol_address_for_identity(alice_gen.identity_key_pair.identity_key(), DEFAULT_DEVICE_ID)
                .expect("alice addr");
        let bob_addr =
            protocol_address_for_identity(bob_gen.identity_key_pair.identity_key(), DEFAULT_DEVICE_ID)
                .expect("bob addr");

        // Build Bob's serverless PQXDH PreKeyBundle (no one-time EC prekey required!)
        let bob_bundle = build_pre_key_bundle(
            bob_gen.registration_id,
            DEFAULT_DEVICE_ID,
            None,
            bob_gen.signed_pre_key.id().unwrap().into(),
            &bob_gen.signed_pre_key.public_key().unwrap().serialize(),
            bob_gen.signed_pre_key.signature().unwrap().to_vec(),
            bob_gen.kyber_last_resort.id().unwrap().into(),
            &bob_gen.kyber_last_resort.public_key().unwrap().serialize(),
            bob_gen.kyber_last_resort.signature().unwrap().to_vec(),
            &bob_gen.identity_key_pair.identity_key().serialize(),
        )
        .expect("bob bundle");

        let mut alice_stores = alice_vault.signal_stores();
        let mut bob_stores = bob_vault.signal_stores();
        let mut rng = OsRng.unwrap_err();
        let now = SystemTime::now();

        process_prekey_bundle(
            &bob_addr,
            &alice_addr,
            &mut alice_stores.session,
            &mut alice_stores.identity,
            &bob_bundle,
            now,
            &mut rng,
        )
        .await
        .expect("process bundle");

        // Alice encrypts PreKeySignalMessage
        let ct1 = message_encrypt(
            b"Kybercall PQXDH CallOffer",
            &bob_addr,
            &alice_addr,
            &mut alice_stores.session,
            &mut alice_stores.identity,
            now,
            &mut rng,
        )
        .await
        .expect("encrypt 1");
        assert_eq!(ct1.message_type(), CiphertextMessageType::PreKey);

        // Bob decrypts PreKeySignalMessage
        let incoming1 = CiphertextMessage::PreKeySignalMessage(
            PreKeySignalMessage::try_from(ct1.serialize()).expect("parse prekey"),
        );
        let pt1 = message_decrypt(
            &incoming1,
            &alice_addr,
            &bob_addr,
            &mut bob_stores.session,
            &mut bob_stores.identity,
            &mut bob_stores.pre_key,
            &bob_stores.signed_pre_key,
            &mut bob_stores.kyber_pre_key,
            &mut rng,
        )
        .await
        .expect("decrypt 1");
        assert_eq!(pt1, b"Kybercall PQXDH CallOffer");

        // Bob replies with Double Ratchet Whisper message
        let ct2 = message_encrypt(
            b"Kybercall CallAnswer",
            &alice_addr,
            &bob_addr,
            &mut bob_stores.session,
            &mut bob_stores.identity,
            now,
            &mut rng,
        )
        .await
        .expect("encrypt 2");
        assert_eq!(ct2.message_type(), CiphertextMessageType::Whisper);

        let pt2 = message_decrypt(
            &ct2,
            &bob_addr,
            &alice_addr,
            &mut alice_stores.session,
            &mut alice_stores.identity,
            &mut alice_stores.pre_key,
            &alice_stores.signed_pre_key,
            &mut alice_stores.kyber_pre_key,
            &mut rng,
        )
        .await
        .expect("decrypt 2");
        assert_eq!(pt2, b"Kybercall CallAnswer");

        // Impersonator claiming Alice's ProtocolAddress with a different IdentityKey MUST be blocked!
        let mallory_vault = KybercallVault::open_in_memory(&[0x03; 32]).expect("mallory vault");
        let mallory_gen = generate_local_identity(2).expect("mallory gen");
        mallory_vault
            .initialize_local_device("Mallory", [0x30; 32], &mallory_gen)
            .expect("init mallory");
        let mut mallory_stores = mallory_vault.signal_stores();
        process_prekey_bundle(
            &bob_addr,
            &alice_addr,
            &mut mallory_stores.session,
            &mut mallory_stores.identity,
            &bob_bundle,
            now,
            &mut rng,
        )
        .await
        .expect("mallory process");
        let forged_ct = message_encrypt(
            b"spoofed offer",
            &bob_addr,
            &alice_addr,
            &mut mallory_stores.session,
            &mut mallory_stores.identity,
            now,
            &mut rng,
        )
        .await
        .expect("forged encrypt");

        let err = message_decrypt(
            &forged_ct,
            &alice_addr,
            &bob_addr,
            &mut bob_stores.session,
            &mut bob_stores.identity,
            &mut bob_stores.pre_key,
            &bob_stores.signed_pre_key,
            &mut bob_stores.kyber_pre_key,
            &mut rng,
        )
        .await
        .expect_err("must reject untrusted identity");
        assert!(matches!(err, SignalProtocolError::UntrustedIdentity(_)));

        // After user explicitly approves identity change, decryption succeeds
        bob_stores
            .identity
            .save_identity(&alice_addr, mallory_gen.identity_key_pair.identity_key())
            .await
            .expect("approve");
        let pt_after_reverify = message_decrypt(
            &forged_ct,
            &alice_addr,
            &bob_addr,
            &mut bob_stores.session,
            &mut bob_stores.identity,
            &mut bob_stores.pre_key,
            &bob_stores.signed_pre_key,
            &mut bob_stores.kyber_pre_key,
            &mut rng,
        )
        .await
        .expect("decrypt after explicit re-verify");
        assert_eq!(pt_after_reverify, b"spoofed offer");
    }

    #[test]
    fn runtime_network_profile_crud_validation_and_uri_roundtrip() {
        let vault = KybercallVault::open_in_memory(&[0x55; 32]).expect("vault");

        // Starts with zero-server LAN profile by default
        let active = vault.get_active_network_profile().expect("active");
        assert_eq!(active.id, "default-lan");
        assert!(active.signaling_endpoints.is_empty());

        // User adds a fully custom self-hosted profile with relay auth & signaling headers
        let custom = NetworkProfile {
            id: "self-hosted".into(),
            name: "My Private Relays".into(),
            iroh_relay_policy: IrohRelayPolicy::CustomOnly {
                relays: vec![RelayServer {
                    url: "https://relay.example.org".into(),
                    name: "Home Relay".into(),
                    enabled: true,
                    auth_mode: RelayAuthMode::BearerToken,
                    auth_secret: Some("super-secret-relay-token".into()),
                    quic_port: Some(7842),
                }],
            },
            discovery: DiscoveryConfig {
                enable_mdns: true,
                custom_pkarr_url: Some("https://pkarr.example.org".into()),
                enable_public_dns_lookup: false,
            },
            signaling_endpoints: vec![SignalingEndpoint {
                id: "nostr-1".into(),
                kind: SignalingBackendKind::NostrRelay,
                url: "wss://nostr.example.org".into(),
                label: "Private Nostr".into(),
                enabled: true,
                custom_headers: vec![
                    HttpHeaderEntry {
                        name: "Authorization".into(),
                        value: "Bearer nostr-key".into(),
                    },
                    HttpHeaderEntry {
                        name: "X-Client".into(),
                        value: "kybercall".into(),
                    },
                ],
            }],
            force_relay_only: true,
            socks5_proxy: Some("socks5h://127.0.0.1:9050".into()),
        };

        assert!(custom.contains_secrets());

        // Portable kybercall-net:// URI round-trip (with secrets)
        let uri = custom.to_share_uri().expect("to uri");
        assert!(uri.starts_with("kybercall-net://profile?v=1&d="));
        let imported = NetworkProfile::from_uri_or_json(&uri).expect("from uri");
        assert_eq!(imported, custom);

        // Redacted sharing URI strips relay secrets and sensitive Authorization header
        let safe_uri = custom
            .to_share_uri_with_options(false)
            .expect("redacted uri");
        let redacted = NetworkProfile::from_uri_or_json(&safe_uri).expect("from redacted uri");
        assert!(!redacted.contains_secrets());
        assert_eq!(redacted.signaling_endpoints[0].custom_headers.len(), 1);
        assert_eq!(redacted.signaling_endpoints[0].custom_headers[0].name, "X-Client");

        vault.save_network_profile(&imported, true, 12345).expect("save");
        assert_eq!(vault.get_active_network_profile().expect("active"), custom);

        // Backwards compatibility: legacy JSON missing auth_mode/auth_secret/quic_port/custom_headers
        let legacy_json = r#"{
            "id": "legacy-1",
            "name": "Legacy",
            "iroh_relay_policy": {
                "CustomOnly": {
                    "relays": [{ "url": "https://legacy.example.org", "name": "Old", "enabled": true }]
                }
            },
            "discovery": { "enable_mdns": true, "custom_pkarr_url": null, "enable_public_dns_lookup": false },
            "signaling_endpoints": [
                { "id": "s1", "kind": "NostrRelay", "url": "wss://legacy.example.org", "label": "Old", "enabled": true }
            ],
            "force_relay_only": false,
            "socks5_proxy": null
        }"#;
        let parsed_legacy = NetworkProfile::from_uri_or_json(legacy_json).expect("legacy parse");
        assert!(!parsed_legacy.contains_secrets());

        // Invalid profile (force_relay_only with disabled relays) rejected
        let mut invalid = NetworkProfile::zero_server_lan_default();
        invalid.force_relay_only = true;
        assert!(invalid.validate().is_err());

        // Enabled relay with auth_mode != None and missing secret must be rejected
        let bad_auth = NetworkProfile {
            id: "bad-auth".into(),
            name: "Bad Auth".into(),
            iroh_relay_policy: IrohRelayPolicy::CustomOnly {
                relays: vec![RelayServer {
                    url: "https://relay.example.org".into(),
                    name: "Missing Key".into(),
                    enabled: true,
                    auth_mode: RelayAuthMode::IrohServicesApiKey,
                    auth_secret: None,
                    quic_port: None,
                }],
            },
            discovery: DiscoveryConfig::default(),
            signaling_endpoints: Vec::new(),
            force_relay_only: false,
            socks5_proxy: None,
        };
        assert!(bad_auth.validate().is_err());
    }

    #[test]
    fn group_chat_voice_duration_and_pending_queue_storage_roundtrip() {
        let vault = KybercallVault::open_in_memory(&[0x77; 32]).expect("vault");

        // 1:1 voice note duration roundtrip + formatted summary preview
        let att = ChatAttachmentRecord {
            message_id: "vn-1".into(),
            file_name: "voice_note.m4a".into(),
            mime_type: "audio/mp4".into(),
            size_bytes: 1234,
            voice_duration_ms: Some(14_600),
            data: vec![0xAA; 16],
        };
        vault.insert_chat_attachment(&att).expect("insert att");
        vault
            .insert_chat_message(&ChatMessageRecord {
                message_id: "vn-1".into(),
                peer_id: "peer-bob".into(),
                outgoing: false,
                text_utf8: String::new(),
                sent_at_ms: 1000,
                delivery_state: ChatDeliveryState::Delivered,
                read_at_ms: None,
                attachment_name: Some("voice_note.m4a".into()),
                attachment_mime: Some("audio/mp4".into()),
                attachment_size: Some(1234),
                voice_duration_ms: Some(14_600),
                file_transfer_id: None,
                file_transfer_status: None,
                file_preview_jpeg: None,
            })
            .expect("insert msg");
        let loaded_att = vault
            .get_chat_attachment("vn-1")
            .expect("get att")
            .expect("present");
        assert_eq!(loaded_att.voice_duration_ms, Some(14_600));
        let summaries = vault.list_chat_summaries().expect("summaries");
        assert_eq!(summaries[0].last_message, "🎙️ Voice note (0:15)");

        // Group creation, messages, unread counts, and pending delivery queue
        vault
            .upsert_group(
                "grp-1",
                "Field Ops",
                &["peer-bob".into(), "peer-carol".into()],
                2000,
            )
            .expect("upsert group");
        vault
            .insert_group_message(&GroupMessageRecord {
                message_id: "gmsg-1".into(),
                group_id: "grp-1".into(),
                sender_peer_id: "peer-bob".into(),
                sender_alias: "Bob".into(),
                outgoing: false,
                text_utf8: "All clear".into(),
                sent_at_ms: 2100,
                delivery_state: ChatDeliveryState::Delivered,
                read_at_ms: None,
                attachment_name: None,
                attachment_mime: None,
                attachment_size: None,
                voice_duration_ms: None,
                file_transfer_id: None,
                file_transfer_status: None,
                file_preview_jpeg: None,
            })
            .expect("insert group msg");

        let groups = vault.list_groups().expect("list groups");
        assert_eq!(groups.len(), 1);
        assert_eq!(groups[0].name, "Field Ops");
        assert_eq!(groups[0].member_peer_ids.len(), 2);
        assert_eq!(groups[0].unread_count, 1);
        assert_eq!(groups[0].last_message, "Bob: All clear");

        vault.mark_group_read("grp-1", 2200).expect("mark read");
        assert_eq!(
            vault.get_group("grp-1").expect("get").expect("some").unread_count,
            0
        );

        // Chunked E2EE file transfer metadata roundtrip & COALESCE chat join
        vault
            .insert_chat_message(&ChatMessageRecord {
                message_id: "ft-msg-1".into(),
                peer_id: "peer-bob".into(),
                outgoing: false,
                text_utf8: String::new(),
                sent_at_ms: 2500,
                delivery_state: ChatDeliveryState::Delivered,
                read_at_ms: None,
                attachment_name: None,
                attachment_mime: None,
                attachment_size: None,
                voice_duration_ms: None,
                file_transfer_id: None,
                file_transfer_status: None,
                file_preview_jpeg: None,
            })
            .expect("insert ft msg");
        vault
            .upsert_file_transfer(&FileTransferRecord {
                transfer_id: "tx-1".into(),
                message_id: "ft-msg-1".into(),
                peer_id: "peer-bob".into(),
                group_id: None,
                outgoing: false,
                file_name: "raw_photo.png".into(),
                mime_type: "image/png".into(),
                total_bytes: 12_500_000,
                chunk_size: 262_144,
                total_chunks: 48,
                completed_chunks: 0,
                file_key: [0x11; 32],
                file_nonce: [0x22; 12],
                file_sha256: [0x33; 32],
                preview_jpeg: Some(vec![0xFF, 0xD8, 0xFF]),
                status: FileTransferStatus::Offered,
                created_at_ms: 2500,
            })
            .expect("upsert ft");
        let joined = vault
            .get_chat_message("ft-msg-1")
            .expect("get")
            .expect("present");
        assert_eq!(joined.attachment_name.as_deref(), Some("raw_photo.png"));
        assert_eq!(joined.attachment_size, Some(12_500_000));
        assert_eq!(joined.file_transfer_id.as_deref(), Some("tx-1"));
        assert_eq!(joined.file_transfer_status.as_deref(), Some("offered"));
        assert_eq!(joined.file_preview_jpeg.as_deref(), Some(&[0xFF, 0xD8, 0xFF][..]));
        vault
            .update_file_transfer_progress("tx-1", 48, FileTransferStatus::Completed)
            .expect("update progress");
        let ft_done = vault.get_file_transfer("tx-1").expect("get").expect("some");
        assert_eq!(ft_done.completed_chunks, 48);
        assert_eq!(ft_done.status, FileTransferStatus::Completed);

        // Offline pending queue deduplicates per (peer, message_id)
        vault
            .enqueue_pending_delivery("peer-carol", "gmsg-2", Some("grp-1"), 2300)
            .expect("enqueue 1");
        vault
            .enqueue_pending_delivery("peer-carol", "gmsg-2", Some("grp-1"), 2301)
            .expect("enqueue dup");
        assert_eq!(
            vault
                .list_pending_deliveries_for_peer("peer-carol")
                .expect("list")
                .len(),
            1
        );
        assert_eq!(
            vault
                .count_pending_deliveries_for_message("gmsg-2")
                .expect("count"),
            1
        );
        vault
            .remove_pending_delivery("peer-carol", "gmsg-2")
            .expect("remove");
        assert!(
            vault
                .list_pending_deliveries_for_peer("peer-carol")
                .expect("list after")
                .is_empty()
        );

        vault.delete_group("grp-1").expect("delete group");
        assert!(vault.list_groups().expect("empty").is_empty());
    }
}
