//! Cross-platform Scytale core engine: Call FSM, Identity/Contact lifecycle,
//! runtime-reconfigurable network profiles, and encrypted media session orchestration.

pub mod call_fsm;
pub mod engine;
pub mod error;
pub mod events;
pub mod logging;

pub use engine::ScytaleCore;
pub use error::{CoreError, CoreResult};
pub use events::{
    CallNetworkMetrics, CallPhase, CallStateSnapshot, CoreEventSink, IncomingCallOffer, LogLevel,
    LogRecord, NoopEventSink,
};
pub use logging::{current_global_log_level, init_tracing_bridge, set_global_log_level};

pub fn core_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

#[cfg(test)]
mod tests {
    use std::sync::{Arc, Mutex};
    use std::time::{Duration, Instant};

    use scytale_crypto::MediaTrackKind;
    use scytale_media::DecryptedMediaFrame;
    use scytale_storage::{
        DiscoveryConfig, IrohRelayPolicy, NetworkProfile, RelayServer, SignalingBackendKind,
        SignalingEndpoint, TrustState,
    };
    use tokio::sync::mpsc;

    use super::*;

    struct RecordingSink {
        incoming_tx: mpsc::UnboundedSender<IncomingCallOffer>,
        state_tx: mpsc::UnboundedSender<CallStateSnapshot>,
        media_tx: mpsc::UnboundedSender<(String, DecryptedMediaFrame)>,
        identity_warnings: Mutex<Vec<String>>,
    }

    impl CoreEventSink for RecordingSink {
        fn on_call_state_changed(&self, snapshot: CallStateSnapshot) {
            let _ = self.state_tx.send(snapshot);
        }

        fn on_incoming_call(&self, offer: IncomingCallOffer) {
            let _ = self.incoming_tx.send(offer);
        }

        fn on_identity_key_changed(&self, peer_id: String, _sn: String) {
            self.identity_warnings.lock().unwrap().push(peer_id);
        }

        fn on_decrypted_media_frame(&self, call_id: String, frame: DecryptedMediaFrame) {
            let _ = self.media_tx.send((call_id, frame));
        }

        fn on_network_metrics(&self, _metrics: CallNetworkMetrics) {}
    }

    #[tokio::test]
    async fn full_end_to_end_serverless_signal_and_sframe_moq_call() {
        let alice = ScytaleCore::open_in_memory(&[0xA1; 32], "Alice", Some(false))
            .await
            .expect("open alice");
        let bob = ScytaleCore::open_in_memory(&[0xB2; 32], "Bob", Some(false))
            .await
            .expect("open bob");

        let (a_inc_tx, _a_inc_rx) = mpsc::unbounded_channel();
        let (a_st_tx, mut a_st_rx) = mpsc::unbounded_channel();
        let (a_med_tx, mut a_med_rx) = mpsc::unbounded_channel();
        alice.set_event_sink(Arc::new(RecordingSink {
            incoming_tx: a_inc_tx,
            state_tx: a_st_tx,
            media_tx: a_med_tx,
            identity_warnings: Mutex::new(Vec::new()),
        }));

        let (b_inc_tx, mut b_inc_rx) = mpsc::unbounded_channel();
        let (b_st_tx, mut b_st_rx) = mpsc::unbounded_channel();
        let (b_med_tx, mut b_med_rx) = mpsc::unbounded_channel();
        bob.set_event_sink(Arc::new(RecordingSink {
            incoming_tx: b_inc_tx,
            state_tx: b_st_tx,
            media_tx: b_med_tx,
            identity_warnings: Mutex::new(Vec::new()),
        }));

        // 1. Out-of-band serverless pairing (full offline Kyber1024 ContactCards)
        let alice_card = alice.export_contact_card(false).expect("alice card");
        let bob_card = bob.export_contact_card(false).expect("bob card");

        let bob_contact = alice
            .import_contact_card(&bob_card, Some("Bob"))
            .expect("alice imports bob");
        let alice_contact = bob
            .import_contact_card(&alice_card, Some("Alice"))
            .expect("bob imports alice");

        // Register direct loopback addresses (simulating LAN/mDNS resolution)
        alice.register_peer_direct_addr(&bob_contact.peer_id, bob.local_endpoint_addr());
        bob.register_peer_direct_addr(&alice_contact.peer_id, alice.local_endpoint_addr());

        // 2. Verify official 60-digit + QR Signal Safety Numbers
        let (alice_sn, _) = alice
            .get_safety_number(&bob_contact.peer_id)
            .expect("alice sn");
        let (bob_sn, _) = bob
            .get_safety_number(&alice_contact.peer_id)
            .expect("bob sn");
        assert_eq!(alice_sn.digits, bob_sn.digits);
        assert!(
            alice
                .verify_safety_number_qr(&bob_contact.peer_id, &bob_sn.scannable_bytes)
                .expect("verify qr")
        );
        let (_, trust) = alice
            .get_safety_number(&bob_contact.peer_id)
            .expect("trust after verify");
        assert_eq!(trust, TrustState::Verified);

        // 3. Alice starts 1:1 E2EE video call over zero-relay Iroh + libsignal PQXDH
        let call_id = alice
            .start_call(&bob_contact.peer_id, true)
            .await
            .expect("start call");

        // Bob receives decrypted incoming offer
        let incoming = tokio::time::timeout(Duration::from_secs(5), b_inc_rx.recv())
            .await
            .expect("incoming timeout")
            .expect("incoming offer");
        assert_eq!(incoming.call_id, call_id);
        assert!(incoming.with_video);

        // 4. Bob answers -> Signal CallAnswer + channel-binding MAC -> MoQ media session starts
        bob.accept_call(&call_id, true).await.expect("bob accept");

        // Wait until both sides reach CallPhase::Active
        wait_for_phase(&mut a_st_rx, CallPhase::Active).await;
        wait_for_phase(&mut b_st_rx, CallPhase::Active).await;
        tokio::time::sleep(Duration::from_millis(120)).await;

        // 5. Bidirectional SFrame-encrypted Opus + H.264 frames over moq-lite-07
        alice
            .send_audio_frame(b"alice-voice-frame", 10)
            .expect("alice audio");
        alice
            .send_video_frame(b"alice-video-keyframe", 20, true)
            .expect("alice video");
        bob.send_audio_frame(b"bob-voice-frame", 15)
            .expect("bob audio");

        let mut bob_got_audio = false;
        let mut bob_got_video = false;
        for _ in 0..2 {
            let (_cid, f) = tokio::time::timeout(Duration::from_secs(5), b_med_rx.recv())
                .await
                .expect("bob media timeout")
                .expect("frame");
            match (f.track, f.payload.as_slice()) {
                (MediaTrackKind::Audio, b"alice-voice-frame") => bob_got_audio = true,
                (MediaTrackKind::Video, b"alice-video-keyframe") => {
                    assert!(f.is_keyframe);
                    bob_got_video = true;
                }
                other => panic!("unexpected frame at bob: {other:?}"),
            }
        }
        assert!(bob_got_audio && bob_got_video);

        let (_cid, a_frame) = tokio::time::timeout(Duration::from_secs(5), a_med_rx.recv())
            .await
            .expect("alice media timeout")
            .expect("frame");
        assert_eq!(a_frame.payload, b"bob-voice-frame");

        // 6. Mid-call SFrame key rotation over Signal Double Ratchet
        let new_kid = alice.rotate_media_keys().await.expect("rotate keys");
        assert_eq!(new_kid, 2);
        tokio::time::sleep(Duration::from_millis(80)).await;

        alice
            .send_audio_frame(b"post-rekey-voice", 90)
            .expect("post rekey audio");
        let (_cid, rekeyed_frame) = tokio::time::timeout(Duration::from_secs(5), b_med_rx.recv())
            .await
            .expect("rekey media timeout")
            .expect("rekeyed frame");
        assert_eq!(rekeyed_frame.payload, b"post-rekey-voice");

        // 7. CVE-2026-113380 immediate atomic teardown verifies < 50ms local shutdown
        let t0 = Instant::now();
        alice.hangup_call_immediate(&call_id);
        assert!(alice.is_call_terminated());
        assert!(t0.elapsed() < Duration::from_millis(50));

        wait_for_phase(&mut b_st_rx, CallPhase::Idle).await;

        alice.shutdown().await;
        bob.shutdown().await;
    }

    #[tokio::test]
    async fn hangup_immediate_preempts_heavy_media_flood_under_50ms() {
        let alice = ScytaleCore::open_in_memory(&[0xD4; 32], "AliceFlood", Some(false))
            .await
            .expect("open alice");
        let bob = ScytaleCore::open_in_memory(&[0xE5; 32], "BobFlood", Some(false))
            .await
            .expect("open bob");

        let (a_inc_tx, _) = mpsc::unbounded_channel();
        let (a_st_tx, mut a_st_rx) = mpsc::unbounded_channel();
        let (a_med_tx, _) = mpsc::unbounded_channel();
        alice.set_event_sink(Arc::new(RecordingSink {
            incoming_tx: a_inc_tx,
            state_tx: a_st_tx,
            media_tx: a_med_tx,
            identity_warnings: Mutex::new(Vec::new()),
        }));

        let (b_inc_tx, mut b_inc_rx) = mpsc::unbounded_channel();
        let (b_st_tx, mut b_st_rx) = mpsc::unbounded_channel();
        let (b_med_tx, _) = mpsc::unbounded_channel();
        bob.set_event_sink(Arc::new(RecordingSink {
            incoming_tx: b_inc_tx,
            state_tx: b_st_tx,
            media_tx: b_med_tx,
            identity_warnings: Mutex::new(Vec::new()),
        }));

        let alice_card = alice.export_contact_card(false).expect("alice card");
        let bob_card = bob.export_contact_card(false).expect("bob card");
        let bob_contact = alice
            .import_contact_card(&bob_card, Some("Bob"))
            .expect("alice imports bob");
        let alice_contact = bob
            .import_contact_card(&alice_card, Some("Alice"))
            .expect("bob imports alice");
        alice.register_peer_direct_addr(&bob_contact.peer_id, bob.local_endpoint_addr());
        bob.register_peer_direct_addr(&alice_contact.peer_id, alice.local_endpoint_addr());

        let call_id = alice
            .start_call(&bob_contact.peer_id, false)
            .await
            .expect("start call");
        let _ = tokio::time::timeout(Duration::from_secs(5), b_inc_rx.recv())
            .await
            .expect("incoming timeout")
            .expect("incoming offer");
        bob.accept_call(&call_id, false).await.expect("bob accept");

        wait_for_phase(&mut a_st_rx, CallPhase::Active).await;
        wait_for_phase(&mut b_st_rx, CallPhase::Active).await;

        // Spawn an aggressive concurrent flood of audio frames + state toggles
        let flood_bob = Arc::clone(&bob);
        let flood_task = tokio::spawn(async move {
            for i in 0u64..500 {
                let _ = flood_bob.send_audio_frame(b"flood-audio-packet", i * 20);
                if i % 50 == 0 {
                    tokio::task::yield_now().await;
                }
            }
        });

        let t0 = Instant::now();
        alice.hangup_call_immediate(&call_id);
        let elapsed = t0.elapsed();
        assert!(alice.is_call_terminated());
        assert!(
            elapsed < Duration::from_millis(50),
            "hangup took {elapsed:?}, exceeding 50ms CVE-2026-113380 budget"
        );
        // Further frames from local capture are immediately dropped/no-oped
        assert!(alice.send_audio_frame(b"must-not-send", 999).is_ok());

        let _ = flood_task.await;
        alice.shutdown().await;
        bob.shutdown().await;
    }

    #[tokio::test]
    async fn runtime_network_profile_hot_reloads_without_restart() {
        let core = ScytaleCore::open_in_memory(&[0xC3; 32], "Carol", Some(false))
            .await
            .expect("open carol");

        // Starts with zero external servers
        let initial = core.get_active_network_profile();
        assert_eq!(initial.iroh_relay_policy, IrohRelayPolicy::Disabled);
        assert!(initial.signaling_endpoints.is_empty());

        // Add & hot-apply a custom self-hosted profile with bearer auth & custom WS header
        let custom = NetworkProfile {
            id: "home-lab".into(),
            name: "Home Lab Relays".into(),
            iroh_relay_policy: IrohRelayPolicy::CustomOnly {
                relays: vec![RelayServer {
                    url: "https://relay.homelab.invalid".into(),
                    name: "Lab Relay".into(),
                    enabled: true,
                    auth_mode: scytale_storage::RelayAuthMode::BearerToken,
                    auth_secret: Some("Bearer my-lab-token".into()),
                    quic_port: Some(7842),
                }],
            },
            discovery: DiscoveryConfig {
                enable_mdns: false,
                custom_pkarr_url: None,
                enable_public_dns_lookup: false,
            },
            signaling_endpoints: vec![SignalingEndpoint {
                id: "ws-1".into(),
                kind: SignalingBackendKind::CustomWebSocketRelay,
                url: "wss://signal.homelab.invalid".into(),
                label: "Lab WS".into(),
                enabled: true,
                custom_headers: vec![scytale_storage::HttpHeaderEntry {
                    name: "X-API-Key".into(),
                    value: "lab-ws-secret".into(),
                }],
            }],
            force_relay_only: false,
            socks5_proxy: None,
        };
        core.save_and_apply_network_profile(custom.clone(), true)
            .await
            .expect("apply custom");
        assert_eq!(core.get_active_network_profile(), custom);

        // Malformed Iroh Services API key must fail cleanly before saving
        let mut bad_services = custom.clone();
        bad_services.id = "bad-services".into();
        bad_services.iroh_relay_policy = IrohRelayPolicy::CustomOnly {
            relays: vec![RelayServer {
                url: "https://us-east1.shared.iroh.link".into(),
                name: "Shared".into(),
                enabled: true,
                auth_mode: scytale_storage::RelayAuthMode::IrohServicesApiKey,
                auth_secret: Some("not-a-valid-services-key".into()),
                quic_port: None,
            }],
        };
        assert!(
            core.save_and_apply_network_profile(bad_services, true)
                .await
                .is_err()
        );

        // Export & re-import via scytale-net:// URI (both full and redacted)
        let uri = core
            .export_network_profile_uri("home-lab")
            .expect("export uri");
        let imported = core
            .import_network_profile_uri(&uri)
            .expect("import uri");
        assert_eq!(imported, custom);

        let redacted_uri = core
            .export_network_profile_uri_with_options("home-lab", false)
            .expect("export redacted uri");
        let redacted = NetworkProfile::from_uri_or_json(&redacted_uri).expect("parse redacted");
        assert!(!redacted.contains_secrets());

        // Hot-switch back to zero-server LAN default
        core.activate_network_profile("default-lan")
            .await
            .expect("switch back");
        assert_eq!(
            core.get_active_network_profile().iroh_relay_policy,
            IrohRelayPolicy::Disabled
        );

        core.shutdown().await;
    }

    #[tokio::test]
    async fn end_to_end_encrypted_chat_with_delivery_receipts_and_unread_counts() {
        let alice = ScytaleCore::open_in_memory(&[0x31; 32], "AliceChat", Some(false))
            .await
            .expect("open alice");
        let bob = ScytaleCore::open_in_memory(&[0x42; 32], "BobChat", Some(false))
            .await
            .expect("open bob");

        let alice_card = alice.export_contact_card(false).expect("alice card");
        let bob_card = bob.export_contact_card(false).expect("bob card");

        let bob_contact = alice
            .import_contact_card(&bob_card, Some("Bob"))
            .expect("alice imports bob");
        let alice_contact = bob
            .import_contact_card(&alice_card, Some("Alice"))
            .expect("bob imports alice");

        alice.register_peer_direct_addr(&bob_contact.peer_id, bob.local_endpoint_addr());
        bob.register_peer_direct_addr(&alice_contact.peer_id, alice.local_endpoint_addr());

        let sent = alice
            .send_chat_message(&bob_contact.peer_id, "Hello Bob over PQXDH!")
            .await
            .expect("alice sends chat");
        assert!(sent.outgoing);

        // Give the live QUIC stream a moment to deliver & bounce the encrypted receipt
        tokio::time::sleep(Duration::from_millis(200)).await;

        let bob_msgs = bob
            .list_chat_messages(&alice_contact.peer_id, 50)
            .expect("bob msgs");
        assert_eq!(bob_msgs.len(), 1);
        assert_eq!(bob_msgs[0].text_utf8, "Hello Bob over PQXDH!");
        assert!(!bob_msgs[0].outgoing);

        // Bob should see 1 unread message before marking read
        let bob_summaries = bob.list_chat_summaries().expect("bob summaries");
        assert_eq!(bob_summaries.len(), 1);
        assert_eq!(bob_summaries[0].unread_count, 1);

        bob.mark_chat_read(&alice_contact.peer_id).expect("mark read");
        let bob_summaries_after = bob.list_chat_summaries().expect("bob summaries after");
        assert_eq!(bob_summaries_after[0].unread_count, 0);

        // Alice should have received Bob's encrypted delivery receipt
        let alice_msgs = alice
            .list_chat_messages(&bob_contact.peer_id, 50)
            .expect("alice msgs");
        assert_eq!(alice_msgs.len(), 1);
        assert_eq!(
            alice_msgs[0].delivery_state,
            scytale_storage::ChatDeliveryState::Delivered
        );

        // Bob replies over the already-cached QUIC connection using Double Ratchet
        let reply = bob
            .send_chat_message(&alice_contact.peer_id, "Loud and clear, Alice!")
            .await
            .expect("bob replies");
        assert!(reply.outgoing);
        tokio::time::sleep(Duration::from_millis(200)).await;

        let alice_msgs_after = alice
            .list_chat_messages(&bob_contact.peer_id, 50)
            .expect("alice msgs after");
        assert_eq!(alice_msgs_after.len(), 2);
        assert_eq!(alice_msgs_after[1].text_utf8, "Loud and clear, Alice!");

        alice.shutdown().await;
        bob.shutdown().await;
    }

    #[tokio::test]
    async fn end_to_end_encrypted_chat_photo_and_document_attachments() {
        let alice = ScytaleCore::open_in_memory(&[0x51; 32], "AliceMedia", Some(false))
            .await
            .expect("open alice");
        let bob = ScytaleCore::open_in_memory(&[0x62; 32], "BobMedia", Some(false))
            .await
            .expect("open bob");

        let alice_card = alice.export_contact_card(false).expect("alice card");
        let bob_card = bob.export_contact_card(false).expect("bob card");
        let bob_contact = alice
            .import_contact_card(&bob_card, Some("Bob"))
            .expect("alice imports bob");
        let alice_contact = bob
            .import_contact_card(&alice_card, Some("Alice"))
            .expect("bob imports alice");

        alice.register_peer_direct_addr(&bob_contact.peer_id, bob.local_endpoint_addr());
        bob.register_peer_direct_addr(&alice_contact.peer_id, alice.local_endpoint_addr());

        // Oversized payload (> 8 MiB) must be rejected cleanly before storing/sending
        let too_large = vec![0xAAu8; crate::engine::MAX_CHAT_ATTACHMENT_BYTES + 1];
        assert!(
            alice
                .send_chat_attachment(
                    &bob_contact.peer_id,
                    "",
                    "huge.bin",
                    "application/octet-stream",
                    too_large,
                )
                .await
                .is_err()
        );

        // Send an encrypted photo with no text caption
        let photo_bytes: Vec<u8> = (0..4096).map(|i| (i % 251) as u8).collect();
        let sent_photo = alice
            .send_chat_attachment(
                &bob_contact.peer_id,
                "",
                "sunset.jpg",
                "image/jpeg",
                photo_bytes.clone(),
            )
            .await
            .expect("send photo attachment");
        assert_eq!(sent_photo.attachment_name.as_deref(), Some("sunset.jpg"));
        assert_eq!(sent_photo.attachment_mime.as_deref(), Some("image/jpeg"));
        assert_eq!(sent_photo.attachment_size, Some(photo_bytes.len() as u64));

        // Send an encrypted PDF document with a caption
        let doc_bytes = b"%PDF-1.7\nEncrypted Scytale spec document payload".to_vec();
        let sent_doc = alice
            .send_chat_attachment(
                &bob_contact.peer_id,
                "Check out this PDF",
                "spec.pdf",
                "application/pdf",
                doc_bytes.clone(),
            )
            .await
            .expect("send doc attachment");
        assert_eq!(sent_doc.text_utf8, "Check out this PDF");

        tokio::time::sleep(Duration::from_millis(250)).await;

        let bob_msgs = bob
            .list_chat_messages(&alice_contact.peer_id, 50)
            .expect("bob list msgs");
        assert_eq!(bob_msgs.len(), 2);
        assert_eq!(bob_msgs[0].attachment_name.as_deref(), Some("sunset.jpg"));
        assert_eq!(bob_msgs[0].attachment_mime.as_deref(), Some("image/jpeg"));
        assert_eq!(bob_msgs[1].attachment_name.as_deref(), Some("spec.pdf"));
        assert_eq!(bob_msgs[1].text_utf8, "Check out this PDF");

        let bob_photo = bob
            .get_chat_attachment(&bob_msgs[0].message_id)
            .expect("bob get photo")
            .expect("photo present");
        assert_eq!(bob_photo.data, photo_bytes);
        assert_eq!(bob_photo.file_name, "sunset.jpg");

        let bob_doc = bob
            .get_chat_attachment(&bob_msgs[1].message_id)
            .expect("bob get doc")
            .expect("doc present");
        assert_eq!(bob_doc.data, doc_bytes);
        assert_eq!(bob_doc.mime_type, "application/pdf");

        // Delivery receipts should mark both outgoing attachments Delivered on Alice's side
        let alice_msgs = alice
            .list_chat_messages(&bob_contact.peer_id, 50)
            .expect("alice list msgs");
        assert_eq!(alice_msgs.len(), 2);
        assert_eq!(
            alice_msgs[0].delivery_state,
            scytale_storage::ChatDeliveryState::Delivered
        );
        assert_eq!(
            alice_msgs[1].delivery_state,
            scytale_storage::ChatDeliveryState::Delivered
        );

        // Summary fallback preview when caption is empty should render photo preview
        let bob_reply_photo = bob
            .send_chat_attachment(
                &alice_contact.peer_id,
                "",
                "reply.png",
                "image/png",
                vec![0x89, b'P', b'N', b'G'],
            )
            .await
            .expect("bob reply photo");
        assert!(bob_reply_photo.outgoing);
        tokio::time::sleep(Duration::from_millis(200)).await;
        let alice_summaries = alice.list_chat_summaries().expect("alice summaries");
        assert_eq!(alice_summaries[0].last_message, "📷 Photo");

        alice.shutdown().await;
        bob.shutdown().await;
    }

    async fn wait_for_phase(
        rx: &mut mpsc::UnboundedReceiver<CallStateSnapshot>,
        target: CallPhase,
    ) {
        let fut = async {
            while let Some(snap) = rx.recv().await {
                if snap.phase == target {
                    return;
                }
            }
            panic!("channel closed before reaching phase {target:?}");
        };
        tokio::time::timeout(Duration::from_secs(8), fut)
            .await
            .unwrap_or_else(|_| panic!("timed out waiting for phase {target:?}"));
    }
}
