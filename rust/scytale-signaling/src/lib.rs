//! Serverless signaling, runtime-configurable network profiles, and Protobuf wire protocol.

pub mod contact_card;
pub mod error;
pub mod network;
pub mod nostr;

pub mod proto {
    include!(concat!(env!("OUT_DIR"), "/scytale.v1.rs"));
}

pub const CONTROL_ALPN: &[u8] = b"/scytale/ctrl/1";

pub use contact_card::{ParsedContactCard, export_contact_card_uri, parse_contact_card_uri};
pub use error::{SignalingError, SignalingResult};
pub use network::{
    EndpointProbeResult, MAX_WIRE_FRAME_BYTES, build_iroh_endpoint, dial_control_peer,
    endpoint_id_from_bytes, hot_reload_iroh_relays, install_rustls_ring_provider,
    probe_endpoint_url, recv_wire_envelope, relay_mode_from_policy, send_wire_envelope,
};
pub use nostr::{
    CustomWsRelayProvider, EphemeralNostrEvent, NOSTR_EPHEMERAL_SIGNAL_KIND, NostrRelayProvider,
    SignalingProvider, build_signaling_providers,
};

#[cfg(test)]
mod tests {
    use std::time::Duration;

    use scytale_crypto::generate_local_identity;
    use scytale_storage::{LocalDeviceRecord, NetworkProfile};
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
}
