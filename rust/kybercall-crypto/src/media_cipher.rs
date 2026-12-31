use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use rand::{RngCore, TryRngCore, rngs::OsRng};
use sframe::frame::validation::{ReplayAttackProtectionStore, Tolerance};
use sframe::frame::{EncryptedFrameView, MediaFrameView, MonotonicCounter};
use sframe::header::KeyId;
use sframe::key::{DecryptionKey, EncryptionKey};
use sframe::CipherSuite;
use sha2::{Sha256, Sha512};
use zeroize::{Zeroize, ZeroizeOnDrop};

use crate::error::{CryptoError, CryptoResult};

/// RFC 9605 cipher suite used for all real-time voice and video media frames.
pub const MEDIA_CIPHER_SUITE: CipherSuite = CipherSuite::AesGcm256Sha512;

/// Replay window tolerance (number of out-of-order frames allowed across independent QUIC streams).
pub const REPLAY_WINDOW_TOLERANCE: usize = 256;

/// Distinguishes audio and video SFrame sub-keys so tracks never share nonce spaces.
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum MediaTrackKind {
    Audio,
    Video,
}

impl MediaTrackKind {
    fn hkdf_label(self) -> &'static [u8] {
        match self {
            Self::Audio => b"kybercall-sframe-audio-v1",
            Self::Video => b"kybercall-sframe-video-v1",
        }
    }
}

/// 32-byte per-direction call media base secret exchanged strictly inside `libsignal`.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct CallMediaSecret(pub [u8; 32]);

impl CallMediaSecret {
    pub fn generate() -> Self {
        let mut bytes = [0u8; 32];
        OsRng.unwrap_err().fill_bytes(&mut bytes);
        Self(bytes)
    }

    pub fn from_slice(slice: &[u8]) -> CryptoResult<Self> {
        if slice.len() != 32 {
            return Err(CryptoError::InvalidKeyLength {
                expected: 32,
                actual: slice.len(),
            });
        }
        let mut arr = [0u8; 32];
        arr.copy_from_slice(slice);
        Ok(Self(arr))
    }

    pub fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }
}

/// Domain-separated sub-key derivation using HKDF-SHA512, binding the SFrame key to
/// `call_id`, `sender_identity_key`, and track kind (Audio vs Video).
fn derive_track_key_material(
    secret: &CallMediaSecret,
    call_id: &str,
    sender_identity_key: &[u8],
    track: MediaTrackKind,
) -> CryptoResult<[u8; 32]> {
    let hk = Hkdf::<Sha512>::new(Some(call_id.as_bytes()), secret.as_bytes());
    let mut info = Vec::with_capacity(track.hkdf_label().len() + sender_identity_key.len() + 1);
    info.extend_from_slice(track.hkdf_label());
    info.push(0x00);
    info.extend_from_slice(sender_identity_key);

    let mut out = [0u8; 32];
    hk.expand(&info, &mut out)
        .map_err(|e| CryptoError::KeyDerivation(e.to_string()))?;
    Ok(out)
}

/// Encrypts outgoing real-time media frames with RFC 9605 SFrame (AES-256-GCM + HKDF-SHA512).
/// Supports zero-drop key rotation and lock-free immediate termination.
pub struct SFrameMediaSender {
    call_id: String,
    sender_identity_key: Vec<u8>,
    track: MediaTrackKind,
    key_id: u64,
    enc_key: EncryptionKey,
    counter: MonotonicCounter,
    terminated: Arc<AtomicBool>,
}

impl SFrameMediaSender {
    pub fn new(
        call_id: String,
        sender_identity_key: Vec<u8>,
        track: MediaTrackKind,
        key_id: u64,
        secret: &CallMediaSecret,
        terminated: Arc<AtomicBool>,
    ) -> CryptoResult<Self> {
        let mut mat = derive_track_key_material(secret, &call_id, &sender_identity_key, track)?;
        let enc_key = EncryptionKey::derive_from(MEDIA_CIPHER_SUITE, key_id, mat)
            .map_err(|e| CryptoError::SFrame(e.to_string()))?;
        mat.zeroize();

        Ok(Self {
            call_id,
            sender_identity_key,
            track,
            key_id,
            enc_key,
            counter: MonotonicCounter::default(),
            terminated,
        })
    }

    pub fn current_key_id(&self) -> u64 {
        self.key_id
    }

    /// Rotates to a fresh `libsignal`-delivered media secret and resets the frame counter.
    pub fn rotate_key(&mut self, new_key_id: u64, new_secret: &CallMediaSecret) -> CryptoResult<()> {
        let mut mat = derive_track_key_material(
            new_secret,
            &self.call_id,
            &self.sender_identity_key,
            self.track,
        )?;
        let enc_key = EncryptionKey::derive_from(MEDIA_CIPHER_SUITE, new_key_id, mat)
            .map_err(|e| CryptoError::SFrame(e.to_string()))?;
        mat.zeroize();

        self.key_id = new_key_id;
        self.enc_key = enc_key;
        self.counter = MonotonicCounter::default();
        Ok(())
    }

    /// Encrypts one encoded audio or video frame with optional authenticated metadata.
    pub fn encrypt_frame(&mut self, plaintext: &[u8], metadata: &[u8]) -> CryptoResult<Vec<u8>> {
        if self.terminated.load(Ordering::Acquire) {
            return Err(CryptoError::Terminated);
        }
        let media_view = if metadata.is_empty() {
            MediaFrameView::try_new(&mut self.counter, plaintext)
        } else {
            MediaFrameView::try_with_meta_data(&mut self.counter, plaintext, metadata)
        }
        .map_err(|e| CryptoError::SFrame(e.to_string()))?;

        let encrypted = media_view
            .encrypt(&self.enc_key)
            .map_err(|e| CryptoError::SFrame(e.to_string()))?;

        let mut out = Vec::with_capacity(
            encrypted.meta_data().len() + encrypted.sframe_cipher_text().len(),
        );
        out.extend_from_slice(encrypted.meta_data());
        out.extend_from_slice(encrypted.sframe_cipher_text());
        Ok(out)
    }
}

/// Decrypts and authenticates incoming RFC 9605 SFrame media packets with sliding-window
/// replay protection and seamless key-rotation overlap.
pub struct SFrameMediaReceiver {
    call_id: String,
    sender_identity_key: Vec<u8>,
    track: MediaTrackKind,
    keys: HashMap<KeyId, DecryptionKey>,
    replay_guard: ReplayAttackProtectionStore,
    terminated: Arc<AtomicBool>,
}

impl SFrameMediaReceiver {
    pub fn new(
        call_id: String,
        sender_identity_key: Vec<u8>,
        track: MediaTrackKind,
        initial_key_id: u64,
        initial_secret: &CallMediaSecret,
        terminated: Arc<AtomicBool>,
    ) -> CryptoResult<Self> {
        let mut receiver = Self {
            call_id,
            sender_identity_key,
            track,
            keys: HashMap::new(),
            replay_guard: ReplayAttackProtectionStore::new(Tolerance::new(REPLAY_WINDOW_TOLERANCE)),
            terminated,
        };
        receiver.install_key(initial_key_id, initial_secret)?;
        Ok(receiver)
    }

    /// Installs a new decryption key while preserving the previous key for in-flight frames.
    pub fn install_key(&mut self, key_id: u64, secret: &CallMediaSecret) -> CryptoResult<()> {
        let mut mat = derive_track_key_material(
            secret,
            &self.call_id,
            &self.sender_identity_key,
            self.track,
        )?;
        let dec_key = DecryptionKey::derive_from(MEDIA_CIPHER_SUITE, key_id, mat)
            .map_err(|e| CryptoError::SFrame(e.to_string()))?;
        mat.zeroize();

        self.keys.insert(key_id, dec_key);
        if self.keys.len() > 2
            && let Some(&oldest) = self.keys.keys().min()
        {
            self.keys.remove(&oldest);
        }
        let active_keys: Vec<KeyId> = self.keys.keys().copied().collect();
        self.replay_guard.retain(|kid| active_keys.contains(&kid));
        Ok(())
    }

    /// Decrypts and validates one SFrame packet (rejects tampered, wrong-key, or replayed frames).
    pub fn decrypt_frame(&mut self, packet: &[u8], metadata_len: usize) -> CryptoResult<Vec<u8>> {
        if self.terminated.load(Ordering::Acquire) {
            return Err(CryptoError::Terminated);
        }
        if packet.len() < metadata_len {
            return Err(CryptoError::SFrame("packet shorter than metadata prefix".into()));
        }
        let view = if metadata_len == 0 {
            EncryptedFrameView::try_new(packet)
        } else {
            let (meta, sframe_data) = packet.split_at(metadata_len);
            EncryptedFrameView::try_with_meta_data(sframe_data, meta)
        }
        .map_err(|e| CryptoError::SFrame(e.to_string()))?;

        let media = view
            .validated_decrypt(&self.keys, &mut self.replay_guard)
            .map_err(|e| CryptoError::SFrame(e.to_string()))?;

        Ok(media.payload().to_vec())
    }

    /// Immediately clears all installed decryption keys.
    pub fn clear_keys(&mut self) {
        self.keys.clear();
    }
}

/// Computes a channel-binding MAC linking the `libsignal` handshake to the two Iroh QUIC endpoints.
pub fn compute_channel_binding_mac(
    secret: &CallMediaSecret,
    call_id: &str,
    endpoint_a: &[u8],
    endpoint_b: &[u8],
    offer_nonce: &[u8],
    answer_nonce: &[u8],
) -> CryptoResult<[u8; 32]> {
    type HmacSha256 = Hmac<Sha256>;
    let mut mac = <HmacSha256 as Mac>::new_from_slice(secret.as_bytes())
        .map_err(|e| CryptoError::KeyDerivation(e.to_string()))?;

    let (first_ep, second_ep) = if endpoint_a <= endpoint_b {
        (endpoint_a, endpoint_b)
    } else {
        (endpoint_b, endpoint_a)
    };

    mac.update(b"kybercall-channel-bind-v1");
    mac.update(first_ep);
    mac.update(second_ep);
    mac.update(call_id.as_bytes());
    mac.update(offer_nonce);
    mac.update(answer_nonce);

    let result = mac.finalize().into_bytes();
    let mut out = [0u8; 32];
    out.copy_from_slice(&result);
    Ok(out)
}

/// Verifies a peer's channel-binding MAC in constant time.
pub fn verify_channel_binding_mac(
    secret: &CallMediaSecret,
    call_id: &str,
    endpoint_a: &[u8],
    endpoint_b: &[u8],
    offer_nonce: &[u8],
    answer_nonce: &[u8],
    expected_mac: &[u8],
) -> CryptoResult<()> {
    type HmacSha256 = Hmac<Sha256>;
    let mut mac = <HmacSha256 as Mac>::new_from_slice(secret.as_bytes())
        .map_err(|e| CryptoError::KeyDerivation(e.to_string()))?;

    let (first_ep, second_ep) = if endpoint_a <= endpoint_b {
        (endpoint_a, endpoint_b)
    } else {
        (endpoint_b, endpoint_a)
    };

    mac.update(b"kybercall-channel-bind-v1");
    mac.update(first_ep);
    mac.update(second_ep);
    mac.update(call_id.as_bytes());
    mac.update(offer_nonce);
    mac.update(answer_nonce);

    mac.verify_slice(expected_mac)
        .map_err(|_| CryptoError::ChannelBindingMismatch)
}

/// Derives a rotating hourly blinded rendezvous tag for serverless Nostr ringing so relays
/// cannot observe persistent sender/recipient relationships.
pub fn derive_blinded_ring_tag(pair_tag_secret: &[u8; 32], unix_epoch_secs: u64) -> CryptoResult<String> {
    let hour_bucket = unix_epoch_secs / 3600;
    let hk = Hkdf::<Sha256>::new(Some(b"kybercall-nostr-blind-tag-v1"), pair_tag_secret);
    let mut out = [0u8; 16];
    hk.expand(&hour_bucket.to_be_bytes(), &mut out)
        .map_err(|e| CryptoError::KeyDerivation(e.to_string()))?;
    Ok(hex::encode(out))
}
