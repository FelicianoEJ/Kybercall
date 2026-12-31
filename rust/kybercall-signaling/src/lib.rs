//! Serverless signaling, runtime-configurable network profiles, and Protobuf wire protocol.

pub mod contact_card;
pub mod error;
pub mod network;
pub mod nostr;

#[allow(clippy::large_enum_variant)]
pub mod proto {
    include!(concat!(env!("OUT_DIR"), "/kybercall.v1.rs"));
}

pub const CONTROL_ALPN: &[u8] = b"/kybercall/ctrl/1";
pub const FILE_TRANSFER_ALPN: &[u8] = b"/kybercall/file/1";

pub use contact_card::{ParsedContactCard, export_contact_card_uri, parse_contact_card_uri};
pub use error::{SignalingError, SignalingResult};
#[cfg(target_os = "android")]
pub use network::install_android_jni_context;
pub use network::{
    EndpointProbeResult, MAX_WIRE_FRAME_BYTES, RelayConnectionStatus, build_iroh_endpoint,
    build_relay_config, build_ws_client_request, default_relay_urls, dial_control_peer,
    dial_file_peer, endpoint_id_from_bytes, hot_reload_iroh_relays, hot_reload_network_profile,
    install_rustls_ring_provider, mint_iroh_services_relay_token, probe_endpoint_url,
    probe_endpoint_url_with_options, recv_wire_envelope, relay_mode_from_policy,
    send_wire_envelope, snapshot_relay_statuses,
};
pub use nostr::{
    CustomWsRelayProvider, EphemeralNostrEvent, NOSTR_EPHEMERAL_SIGNAL_KIND, NostrRelayProvider,
    SignalingProvider, build_signaling_providers,
};

#[cfg(test)]
mod tests {
    use std::time::Duration;

    use kybercall_crypto::generate_local_identity;
    use kybercall_storage::{LocalDeviceRecord, NetworkProfile};
    use tokio::net::TcpListener;

    use super::*;
    use crate::proto::{CiphertextKind, WireEnvelope};

    #[test]
    fn contact_card_full_offline_and_compact_roundtrip() {
        let generated = generate_local_identity(2).expect("gen");
        let local = LocalDeviceRecord {
            display_name: "Alice".into(),
            registration_id: generated.registration_id,
            device_id: 1,
            identity_public_key: generated.identity_key_pair.identity_key().serialize().to_vec(),
            iroh_secret_key: [0xAB; 32],
            active_signed_prekey_id: 1,
            active_kyber_prekey_id: 1,
            next_one_time_prekey_id: 3,
        };
        let ep_id = [0xCD; 32];
        let tag_secret = [0xEF; 32];

        // Full offline pairing card embeds Kyber1024 and builds a valid PreKeyBundle immediately
        let full_uri = export_contact_card_uri(
            &local,
            ep_id,
            &generated.signed_pre_key,
            &generated.kyber_last_resort,
            vec!["wss://relay.example.org".into()],
            tag_secret,
            false,
        )
        .expect("export full");
        let parsed_full = parse_contact_card_uri(&full_uri).expect("parse full");
        assert_eq!(parsed_full.display_name, "Alice");
        assert_eq!(parsed_full.iroh_endpoint_id, ep_id);
        assert!(parsed_full.to_pre_key_bundle().is_ok());

        // Compact QR pairing card is tiny and pins SHA-256 of Kyber key
        let compact_uri = export_contact_card_uri(
            &local,
            ep_id,
            &generated.signed_pre_key,
            &generated.kyber_last_resort,
            vec![],
            tag_secret,
            true,
        )
        .expect("export compact");
        assert!(compact_uri.len() < 400);
        let parsed_compact = parse_contact_card_uri(&compact_uri).expect("parse compact");
        assert!(parsed_compact.kyber_prekey.is_none());
        assert_eq!(parsed_compact.kyber_prekey_sha256.len(), 32);
    }

    #[test]
    fn ephemeral_nostr_event_signs_verifies_and_uses_unique_keys() {
        let env = WireEnvelope {
            version: 1,
            sender_identity_key: vec![0x05; 33],
            sender_device_id: 1,
            ciphertext_kind: CiphertextKind::Prekey as i32,
            signal_ciphertext: b"opaque-signal-bytes".to_vec(),
            sent_at_ms: 1_700_000_000_000,
        };

        let ev1 = EphemeralNostrEvent::wrap_envelope("blinded-tag-01", &env).expect("wrap 1");
        let ev2 = EphemeralNostrEvent::wrap_envelope("blinded-tag-01", &env).expect("wrap 2");
        // Every envelope uses a brand-new ephemeral secp256k1 key so relays cannot correlate senders
        assert_ne!(ev1.pubkey, ev2.pubkey);

        let unwrapped = ev1.verify_and_unwrap().expect("verify & unwrap");
        assert_eq!(unwrapped.signal_ciphertext, b"opaque-signal-bytes");

        // Tampered content fails digest/signature verification
        let mut tampered = ev1;
        tampered.content.push('A');
        assert!(tampered.verify_and_unwrap().is_err());
    }

    #[tokio::test]
    async fn zero_relay_iroh_loopback_wire_envelope_exchange() {
        let mut profile = NetworkProfile::zero_server_lan_default();
        profile.discovery.enable_mdns = false; // deterministic pure loopback in CI sandbox

        let ep_a = build_iroh_endpoint([0x11; 32], &profile, vec![])
            .await
            .expect("bind A");
        let ep_b = build_iroh_endpoint([0x22; 32], &profile, vec![])
            .await
            .expect("bind B");

        let b_addr = ep_b.addr();
        let expected_env = WireEnvelope {
            version: 1,
            sender_identity_key: vec![0x05; 33],
            sender_device_id: 1,
            ciphertext_kind: CiphertextKind::Whisper as i32,
            signal_ciphertext: b"encrypted-call-offer".to_vec(),
            sent_at_ms: 42,
        };

        let accept_task = tokio::spawn(async move {
            let incoming = ep_b.accept().await.expect("incoming");
            let conn = incoming.await.expect("accept conn");
            let got = recv_wire_envelope(&conn).await.expect("recv");
            ep_b.close().await;
            got
        });

        let conn_a = dial_control_peer(&ep_a, b_addr).await.expect("dial B");
        send_wire_envelope(&conn_a, &expected_env)
            .await
            .expect("send");

        let received = tokio::time::timeout(Duration::from_secs(5), accept_task)
            .await
            .expect("timeout")
            .expect("join");
        assert_eq!(received.signal_ciphertext, b"encrypted-call-offer");
        ep_a.close().await;
    }

    #[tokio::test]
    async fn endpoint_probe_detects_reachable_and_unreachable_servers() {
        let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
        let port = listener.local_addr().unwrap().port();
        let ok = probe_endpoint_url(
            &format!("https://127.0.0.1:{port}"),
            None,
            Duration::from_secs(2),
        )
        .await;
        assert!(ok.reachable);
        assert!(ok.rtt_ms.is_some());

        let bad = probe_endpoint_url("not-a-url", None, Duration::from_millis(500)).await;
        assert!(!bad.reachable);
    }

    #[test]
    fn iroh_services_api_key_mints_scoped_relay_token_and_builds_configs() {
        let project_key = iroh::SecretKey::from_bytes(&[0x77; 32]);
        let cloud_id = iroh::SecretKey::from_bytes(&[0x88; 32]).public();
        let api_secret = iroh_services::ApiSecret::new(project_key, cloud_id);
        let secret_str = api_secret.to_string();
        assert!(secret_str.starts_with("services"));

        let local_ep_id = iroh::SecretKey::from_bytes(&[0x99; 32]).public();
        let relay = kybercall_storage::RelayServer {
            url: "https://us-east1.shared.iroh.link".into(),
            name: "n0 Shared".into(),
            enabled: true,
            auth_mode: kybercall_storage::RelayAuthMode::IrohServicesApiKey,
            auth_secret: Some(secret_str),
            quic_port: Some(0),
        };
        let cfg = build_relay_config(&relay, local_ep_id).expect("build cfg");
        let minted = cfg.auth_token.expect("minted token present");
        assert!(!minted.is_empty());
        assert!(minted.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit()));
        assert!(cfg.quic.is_none());

        // Bearer token strips leading "Bearer " prefix cleanly and supports custom QAD port
        let bearer_relay = kybercall_storage::RelayServer {
            url: "https://relay.example.org".into(),
            name: "Self Hosted".into(),
            enabled: true,
            auth_mode: kybercall_storage::RelayAuthMode::BearerToken,
            auth_secret: Some("Bearer raw-secret-123".into()),
            quic_port: Some(8842),
        };
        let bearer_cfg = build_relay_config(&bearer_relay, local_ep_id).expect("bearer cfg");
        assert_eq!(bearer_cfg.auth_token.as_deref(), Some("raw-secret-123"));
        assert_eq!(bearer_cfg.quic.as_ref().map(|q| q.port), Some(8842));

        // Invalid services key produces a clear error
        assert!(mint_iroh_services_relay_token("not-a-ticket", local_ep_id).is_err());
    }

    #[test]
    fn websocket_request_attaches_custom_headers() {
        let headers = vec![
            kybercall_storage::HttpHeaderEntry {
                name: "Authorization".into(),
                value: "Bearer ws-secret".into(),
            },
            kybercall_storage::HttpHeaderEntry {
                name: "X-Custom-Tenant".into(),
                value: "alpha".into(),
            },
        ];
        let req = build_ws_client_request("wss://signal.example.org/ws", &headers)
            .expect("build ws req");
        assert_eq!(
            req.headers().get("authorization").and_then(|v| v.to_str().ok()),
            Some("Bearer ws-secret")
        );
        assert_eq!(
            req.headers().get("x-custom-tenant").and_then(|v| v.to_str().ok()),
            Some("alpha")
        );
    }

    #[tokio::test]
    async fn zero_server_endpoint_stays_offline_and_supports_live_relay_hot_reload() {
        let mut zero = NetworkProfile::zero_server_lan_default();
        zero.discovery.enable_mdns = false;

        let ep = build_iroh_endpoint([0x55; 32], &zero, vec![])
            .await
            .expect("bind zero-server endpoint");

        // Zero relays configured => stays completely offline with zero relay connections
        assert!(
            tokio::time::timeout(Duration::from_millis(300), ep.online())
                .await
                .is_err()
        );
        assert!(snapshot_relay_statuses(&ep).is_empty());

        // Switching policy to a custom relay hot-inserts it into the live RelayTransport
        let mut with_relay = zero.clone();
        with_relay.id = "custom-hot-reload".into();
        with_relay.name = "Custom Relay".into();
        with_relay.iroh_relay_policy = kybercall_storage::IrohRelayPolicy::CustomOnly {
            relays: vec![kybercall_storage::RelayServer {
                url: "https://127.0.0.1:1".into(),
                name: "Local Test".into(),
                enabled: true,
                auth_mode: kybercall_storage::RelayAuthMode::None,
                auth_secret: None,
                quic_port: Some(0),
            }],
        };

        let mode = relay_mode_from_policy(&zero.iroh_relay_policy, ep.id()).expect("mode");
        assert!(matches!(mode, iroh::RelayMode::Custom(_)));

        hot_reload_network_profile(&ep, [0x55; 32], &zero, &with_relay)
            .await
            .expect("hot reload custom relay");
        hot_reload_network_profile(&ep, [0x55; 32], &with_relay, &zero)
            .await
            .expect("hot reload back to zero-server");

        ep.close().await;
    }
}
