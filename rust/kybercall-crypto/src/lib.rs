//! Kybercall cryptographic foundation: `signalapp/libsignal` PQXDH/Double Ratchet/SPQR,
//! Signal Safety Numbers, RFC 9605 SFrame media encryption, and QUIC↔Signal channel binding.

pub mod error;
pub mod file_cipher;
pub mod identity;
pub mod media_cipher;
pub mod safety_number;

pub use error::{CryptoError, CryptoResult};
pub use file_cipher::{
    DEFAULT_FILE_CHUNK_SIZE, FILE_AUTH_TAG_LEN, FileEncryptionMaterial, build_chunk_aad,
    compute_file_pull_mac, decrypt_file_chunk, derive_chunk_nonce, encrypt_file_chunk,
    sha256_digest, verify_file_pull_mac,
};
pub use identity::{
    DEFAULT_DEVICE_ID, GeneratedLocalIdentity, build_pre_key_bundle, generate_kyber_pre_key,
    generate_local_identity, generate_one_time_pre_keys, generate_signed_pre_key,
    peer_id_from_identity_key, protocol_address_for_identity,
};
pub use media_cipher::{
    CallMediaSecret, MEDIA_CIPHER_SUITE, MediaTrackKind, SFrameMediaReceiver, SFrameMediaSender,
    compute_channel_binding_mac, derive_blinded_ring_tag, verify_channel_binding_mac,
};
pub use safety_number::{
    SAFETY_NUMBER_ITERATIONS, SAFETY_NUMBER_VERSION, SafetyNumber, compute_safety_number,
    verify_scannable_safety_number,
};

pub const PROTOCOL_VERSION: u32 = 1;

#[cfg(test)]
mod tests {
    use std::sync::Arc;
    use std::sync::atomic::{AtomicBool, Ordering};

    use super::*;

    #[test]
    fn safety_numbers_are_symmetric_and_verifiable_via_qr() {
        let alice = generate_local_identity(2).expect("alice identity");
        let bob = generate_local_identity(2).expect("bob identity");
        let mallory = generate_local_identity(2).expect("mallory identity");

        let alice_fp = compute_safety_number(
            alice.identity_key_pair.identity_key(),
            bob.identity_key_pair.identity_key(),
        )
        .expect("alice fp");
        let bob_fp = compute_safety_number(
            bob.identity_key_pair.identity_key(),
            alice.identity_key_pair.identity_key(),
        )
        .expect("bob fp");

        assert_eq!(alice_fp.digits.len(), 60);
        assert_eq!(alice_fp.digits, bob_fp.digits);
        assert_eq!(alice_fp.formatted, bob_fp.formatted);

        // Alice scans Bob's QR code -> matches
        assert!(
            verify_scannable_safety_number(
                alice.identity_key_pair.identity_key(),
                bob.identity_key_pair.identity_key(),
                &bob_fp.scannable_bytes
            )
            .expect("verify bob qr")
        );

        // Mallory's QR code fails verification
        let mallory_fp = compute_safety_number(
            mallory.identity_key_pair.identity_key(),
            alice.identity_key_pair.identity_key(),
        )
        .expect("mallory fp");
        assert!(
            !verify_scannable_safety_number(
                alice.identity_key_pair.identity_key(),
                bob.identity_key_pair.identity_key(),
                &mallory_fp.scannable_bytes
            )
            .expect("verify mallory qr")
        );
    }

    #[test]
    fn sframe_encrypt_decrypt_replay_tamper_rotation_and_termination() {
        let terminated = Arc::new(AtomicBool::new(false));
        let call_id = "call-001".to_string();
        let sender_id = b"alice-id-key-bytes".to_vec();
        let secret_k1 = CallMediaSecret::generate();

        let mut tx = SFrameMediaSender::new(
            call_id.clone(),
            sender_id.clone(),
            MediaTrackKind::Audio,
            1,
            &secret_k1,
            terminated.clone(),
        )
        .expect("tx");
        let mut rx = SFrameMediaReceiver::new(
            call_id.clone(),
            sender_id.clone(),
            MediaTrackKind::Audio,
            1,
            &secret_k1,
            terminated.clone(),
        )
        .expect("rx");

        let frame1 = tx.encrypt_frame(b"opus-frame-1", &[]).expect("enc 1");
        let frame2 = tx.encrypt_frame(b"opus-frame-2", &[]).expect("enc 2");
        assert_ne!(&frame1[..], b"opus-frame-1");

        // Out-of-order decryption succeeds
        assert_eq!(rx.decrypt_frame(&frame2, 0).expect("dec 2"), b"opus-frame-2");
        assert_eq!(rx.decrypt_frame(&frame1, 0).expect("dec 1"), b"opus-frame-1");

        // Replay of frame1 MUST fail
        assert!(rx.decrypt_frame(&frame1, 0).is_err());

        // Tampered ciphertext MUST fail authentication
        let mut tampered = tx.encrypt_frame(b"opus-frame-3", &[]).expect("enc 3");
        let last = tampered.len() - 1;
        tampered[last] ^= 0xFF;
        assert!(rx.decrypt_frame(&tampered, 0).is_err());

        // Key rotation with in-flight overlap from key 1 + new frames from key 2
        let inflight_k1 = tx.encrypt_frame(b"late-k1-frame", &[]).expect("late k1");
        let secret_k2 = CallMediaSecret::generate();
        tx.rotate_key(2, &secret_k2).expect("tx rotate");
        rx.install_key(2, &secret_k2).expect("rx install k2");

        let frame_k2 = tx.encrypt_frame(b"new-k2-frame", &[]).expect("enc k2");
        assert_eq!(rx.decrypt_frame(&frame_k2, 0).expect("dec k2"), b"new-k2-frame");
        assert_eq!(rx.decrypt_frame(&inflight_k1, 0).expect("dec late k1"), b"late-k1-frame");

        // Domain separation: Video track with same secret CANNOT decrypt Audio frame
        let mut wrong_track_rx = SFrameMediaReceiver::new(
            call_id,
            sender_id,
            MediaTrackKind::Video,
            2,
            &secret_k2,
            terminated.clone(),
        )
        .expect("wrong track rx");
        assert!(wrong_track_rx.decrypt_frame(&frame_k2, 0).is_err());

        // Atomic termination immediately blocks further encrypt/decrypt
        terminated.store(true, Ordering::Release);
        assert!(matches!(
            tx.encrypt_frame(b"after-hangup", &[]),
            Err(CryptoError::Terminated)
        ));
    }

    #[test]
    fn channel_binding_detects_endpoint_substitution() {
        let secret = CallMediaSecret::generate();
        let mac = compute_channel_binding_mac(
            &secret,
            "call-xyz",
            b"ep-alice",
            b"ep-bob",
            b"nonce-a",
            b"nonce-b",
        )
        .expect("mac");

        // Symmetric endpoint order verifies identically
        verify_channel_binding_mac(
            &secret,
            "call-xyz",
            b"ep-bob",
            b"ep-alice",
            b"nonce-a",
            b"nonce-b",
            &mac,
        )
        .expect("valid binding");

        // MITM substituting endpoint fails verification
        assert!(matches!(
            verify_channel_binding_mac(
                &secret,
                "call-xyz",
                b"ep-mallory",
                b"ep-bob",
                b"nonce-a",
                b"nonce-b",
                &mac,
            ),
            Err(CryptoError::ChannelBindingMismatch)
        ));
    }

    #[test]
    fn blinded_ring_tags_rotate_hourly() {
        let secret = [0x42u8; 32];
        let t1 = derive_blinded_ring_tag(&secret, 1_700_000_100).expect("t1");
        let t2 = derive_blinded_ring_tag(&secret, 1_700_000_200).expect("t2");
        let t_next_hour = derive_blinded_ring_tag(&secret, 1_700_004_000).expect("t3");
        assert_eq!(t1, t2);
        assert_ne!(t1, t_next_hour);
    }
}
