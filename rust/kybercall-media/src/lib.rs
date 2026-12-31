//! Encrypted Media over QUIC (`moq-lite-07` via `moq-transport-iroh`) with mandatory
//! RFC 9605 SFrame encryption and out-of-band atomic teardown protection.

pub mod error;
pub mod session;

pub use error::{MediaError, MediaResult};
pub use moq_transport_iroh::ALPN as MOQ_MEDIA_ALPN;
pub use session::{DecryptedMediaFrame, EncryptedMoqSession, MediaStatsSnapshot};

pub const AUDIO_TRACK_NAME: &str = "audio/opus-sframe";
pub const VIDEO_TRACK_NAME: &str = "video/h264-sframe";

#[cfg(test)]
mod tests {
    use std::sync::Arc;
    use std::sync::atomic::AtomicBool;
    use std::time::Duration;

    use iroh::endpoint::presets;
    use iroh::{Endpoint, RelayMode, SecretKey};
    use kybercall_crypto::{CallMediaSecret, MediaTrackKind};

    use super::*;

    #[allow(deprecated)]
    async fn test_endpoint(seed: u8) -> Endpoint {
        let _ = rustls::crypto::ring::default_provider().install_default();
        Endpoint::builder(presets::Minimal)
            .secret_key(SecretKey::from_bytes(&[seed; 32]))
            .alpns(vec![MOQ_MEDIA_ALPN.to_vec()])
            .relay_mode(RelayMode::Disabled)
            .bind()
            .await
            .expect("bind endpoint")
    }

    #[tokio::test]
    async fn sframe_over_moq_iroh_bidirectional_audio_video_and_key_rotation() {
        let ep_alice = test_endpoint(0x31).await;
        let ep_bob = test_endpoint(0x32).await;
        let bob_addr = ep_bob.addr();

        let call_id = "call-moq-e2e-1".to_string();
        let token = vec![0x99; 32];
        let alice_id = vec![0xA1; 33];
        let bob_id = vec![0xB2; 33];
        let alice_tx_secret = CallMediaSecret::generate();
        let bob_tx_secret = CallMediaSecret::generate();

        let term_alice = Arc::new(AtomicBool::new(false));
        let term_bob = Arc::new(AtomicBool::new(false));

        let accept_bob = {
            let call_id = call_id.clone();
            let token = token.clone();
            let alice_id = alice_id.clone();
            let bob_id = bob_id.clone();
            let alice_tx_secret = alice_tx_secret.clone();
            let bob_tx_secret = bob_tx_secret.clone();
            let term_bob = term_bob.clone();
            tokio::spawn(async move {
                let inc = ep_bob.accept().await.expect("incoming");
                let conn = inc.await.expect("conn");
                let res = EncryptedMoqSession::accept_callee(
                    conn,
                    call_id,
                    &token,
                    bob_id,
                    alice_id,
                    1,
                    &bob_tx_secret,
                    1,
                    &alice_tx_secret,
                    true,
                    term_bob,
                )
                .await
                .expect("accept callee");
                (ep_bob, res)
            })
        };

        let (alice_sess, mut alice_rx) = EncryptedMoqSession::connect_caller(
            &ep_alice,
            bob_addr,
            call_id,
            token,
            alice_id,
            bob_id,
            1,
            &alice_tx_secret,
            1,
            &bob_tx_secret,
            true,
            term_alice,
        )
        .await
        .expect("connect caller");

        let (ep_bob, (bob_sess, mut bob_rx)) =
            tokio::time::timeout(Duration::from_secs(5), accept_bob)
                .await
                .expect("accept timeout")
                .expect("join");

        // Give MoQ subscriptions a brief moment to register
        tokio::time::sleep(Duration::from_millis(120)).await;

        // Alice sends Opus audio + H.264 video keyframe + delta frame
        alice_sess
            .send_audio_frame(b"alice-opus-packet-1", 10)
            .expect("send audio");
        alice_sess
            .send_video_frame(b"alice-h264-idr-keyframe", 20, true)
            .expect("send keyframe");
        alice_sess
            .send_video_frame(b"alice-h264-p-frame", 53, false)
            .expect("send delta");

        // Bob sends Opus audio back
        bob_sess
            .send_audio_frame(b"bob-opus-reply", 15)
            .expect("bob send audio");

        // Collect Bob's 3 received frames from Alice
        let mut got_audio = false;
        let mut got_keyframe = false;
        let mut got_delta = false;
        for _ in 0..3 {
            let frame = tokio::time::timeout(Duration::from_secs(5), bob_rx.recv())
                .await
                .expect("bob recv timeout")
                .expect("frame");
            match (frame.track, frame.payload.as_slice()) {
                (MediaTrackKind::Audio, b"alice-opus-packet-1") => got_audio = true,
                (MediaTrackKind::Video, b"alice-h264-idr-keyframe") => {
                    assert!(frame.is_keyframe);
                    got_keyframe = true;
                }
                (MediaTrackKind::Video, b"alice-h264-p-frame") => {
                    assert!(!frame.is_keyframe);
                    got_delta = true;
                }
                other => panic!("unexpected frame: {other:?}"),
            }
        }
        assert!(got_audio && got_keyframe && got_delta);

        // Alice receives Bob's audio reply
        let bob_reply = tokio::time::timeout(Duration::from_secs(5), alice_rx.recv())
            .await
            .expect("alice recv timeout")
            .expect("reply");
        assert_eq!(bob_reply.track, MediaTrackKind::Audio);
        assert_eq!(bob_reply.payload, b"bob-opus-reply");

        // Mid-call SFrame key rotation (key 1 -> key 2)
        let rotated_secret = CallMediaSecret::generate();
        bob_sess
            .install_rx_key(2, &rotated_secret)
            .expect("bob install k2");
        alice_sess
            .rotate_tx_key(2, &rotated_secret)
            .expect("alice rotate k2");
        alice_sess
            .send_audio_frame(b"post-rotation-opus", 90)
            .expect("send k2 audio");

        let post_rot = tokio::time::timeout(Duration::from_secs(5), bob_rx.recv())
            .await
            .expect("post rot timeout")
            .expect("post rot frame");
        assert_eq!(post_rot.payload, b"post-rotation-opus");

        // Immediate atomic teardown blocks any subsequent frame send
        alice_sess.terminate_immediately();
        bob_sess.terminate_immediately();
        assert!(matches!(
            alice_sess.send_audio_frame(b"must-not-send", 120),
            Err(MediaError::Terminated)
        ));

        ep_alice.close().await;
        ep_bob.close().await;
    }

    #[tokio::test]
    async fn moq_rejects_unauthorized_setup_token() {
        let ep_alice = test_endpoint(0x41).await;
        let ep_bob = test_endpoint(0x42).await;
        let bob_addr = ep_bob.addr();

        let secret = CallMediaSecret::generate();
        let term = Arc::new(AtomicBool::new(false));

        let accept_bob = {
            let secret = secret.clone();
            let term = term.clone();
            tokio::spawn(async move {
                let inc = ep_bob.accept().await.expect("inc");
                let conn = inc.await.expect("conn");
                let res = EncryptedMoqSession::accept_callee(
                    conn,
                    "call-auth".into(),
                    &[0xAA; 32],
                    vec![1; 33],
                    vec![2; 33],
                    1,
                    &secret,
                    1,
                    &secret,
                    false,
                    term,
                )
                .await;
                ep_bob.close().await;
                res.err()
            })
        };

        let _caller_res = EncryptedMoqSession::connect_caller(
            &ep_alice,
            bob_addr,
            "call-auth".into(),
            vec![0xBB; 32], // Wrong MoQ auth token!
            vec![2; 33],
            vec![1; 33],
            1,
            &secret,
            1,
            &secret,
            false,
            term,
        )
        .await;

        let err = tokio::time::timeout(Duration::from_secs(5), accept_bob)
            .await
            .expect("timeout")
            .expect("join");
        assert!(
            matches!(err, Some(MediaError::UnauthorizedToken)),
            "expected UnauthorizedToken, got: {err:?}"
        );
        drop(_caller_res);
        ep_alice.close().await;
    }
}
