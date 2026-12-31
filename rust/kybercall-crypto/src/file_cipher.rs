//! Authenticated chunked end-to-end file encryption (AES-256-GCM + SHA-256 + pull-auth HMAC).
//!
//! Each large file transfer generates a fresh 32-byte random `file_key` and 12-byte `base_nonce`,
//! delivered strictly inside a Signal Protocol (`libsignal` Double Ratchet) `ChatEnvelope` offer.
//! Every 256 KiB chunk is encrypted independently with a deterministic XOR-derived nonce and
//! associated data binding `(transfer_id, chunk_index, total_chunks, total_bytes)` to prevent
//! chunk reordering, truncation, or cross-transfer splicing.

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Key, Nonce};
use hmac::{Hmac, Mac};
use rand::RngCore;
use sha2::{Digest, Sha256};
use zeroize::{Zeroize, ZeroizeOnDrop};

use crate::error::{CryptoError, CryptoResult};

type HmacSha256 = Hmac<Sha256>;

/// Default plaintext chunk size for encrypted P2P file transfers (256 KiB).
pub const DEFAULT_FILE_CHUNK_SIZE: usize = 256 * 1024;

/// AES-256-GCM authentication tag size in bytes.
pub const FILE_AUTH_TAG_LEN: usize = 16;

/// Ephemeral per-file AES-256-GCM key and base nonce, zeroized on drop.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct FileEncryptionMaterial {
    pub file_key: [u8; 32],
    pub base_nonce: [u8; 12],
}

impl FileEncryptionMaterial {
    /// Generates fresh cryptographically secure key material for one file transfer.
    pub fn generate() -> Self {
        let mut file_key = [0u8; 32];
        let mut base_nonce = [0u8; 12];
        let mut rng = rand::rng();
        rng.fill_bytes(&mut file_key);
        rng.fill_bytes(&mut base_nonce);
        Self {
            file_key,
            base_nonce,
        }
    }
}

/// Derives a unique 96-bit AES-GCM nonce for `chunk_index` by XORing the big-endian
/// chunk counter into the trailing 4 bytes of `base_nonce`.
pub fn derive_chunk_nonce(base_nonce: &[u8; 12], chunk_index: u32) -> [u8; 12] {
    let mut nonce = *base_nonce;
    let ctr = chunk_index.to_be_bytes();
    for i in 0..4 {
        nonce[8 + i] ^= ctr[i];
    }
    nonce
}

/// Builds domain-separated AAD binding a chunk to its transfer ID, position, and total length.
pub fn build_chunk_aad(
    transfer_id: &str,
    chunk_index: u32,
    total_chunks: u32,
    total_bytes: u64,
) -> Vec<u8> {
    let mut aad = Vec::with_capacity(24 + transfer_id.len() + 16);
    aad.extend_from_slice(b"kybercall-file-chunk-v1:");
    aad.extend_from_slice(transfer_id.as_bytes());
    aad.push(0x00);
    aad.extend_from_slice(&chunk_index.to_be_bytes());
    aad.extend_from_slice(&total_chunks.to_be_bytes());
    aad.extend_from_slice(&total_bytes.to_be_bytes());
    aad
}

/// Encrypts one plaintext chunk using AES-256-GCM with chunk-bound nonce & AAD.
pub fn encrypt_file_chunk(
    file_key: &[u8; 32],
    base_nonce: &[u8; 12],
    transfer_id: &str,
    chunk_index: u32,
    total_chunks: u32,
    total_bytes: u64,
    plaintext: &[u8],
) -> CryptoResult<Vec<u8>> {
    let key = Key::<Aes256Gcm>::from(*file_key);
    let cipher = Aes256Gcm::new(&key);
    let nonce_bytes = derive_chunk_nonce(base_nonce, chunk_index);
    let nonce = Nonce::from(nonce_bytes);
    let aad = build_chunk_aad(transfer_id, chunk_index, total_chunks, total_bytes);
    cipher
        .encrypt(
            &nonce,
            Payload {
                msg: plaintext,
                aad: &aad,
            },
        )
        .map_err(|_| CryptoError::SFrame("file chunk AES-256-GCM encryption failed".into()))
}

/// Decrypts and authenticates one chunk using AES-256-GCM with chunk-bound nonce & AAD.
pub fn decrypt_file_chunk(
    file_key: &[u8; 32],
    base_nonce: &[u8; 12],
    transfer_id: &str,
    chunk_index: u32,
    total_chunks: u32,
    total_bytes: u64,
    ciphertext: &[u8],
) -> CryptoResult<Vec<u8>> {
    let key = Key::<Aes256Gcm>::from(*file_key);
    let cipher = Aes256Gcm::new(&key);
    let nonce_bytes = derive_chunk_nonce(base_nonce, chunk_index);
    let nonce = Nonce::from(nonce_bytes);
    let aad = build_chunk_aad(transfer_id, chunk_index, total_chunks, total_bytes);
    cipher
        .decrypt(
            &nonce,
            Payload {
                msg: ciphertext,
                aad: &aad,
            },
        )
        .map_err(|_| {
            CryptoError::SFrame(format!(
                "file chunk #{chunk_index} authentication failed (tampered or wrong key)"
            ))
        })
}

/// Computes an HMAC-SHA256 authorization token proving the requester knows `file_key`
/// (which was only delivered inside Signal Protocol) before the sender serves chunks over `/kybercall/file/1`.
pub fn compute_file_pull_mac(
    file_key: &[u8; 32],
    transfer_id: &str,
    start_chunk: u32,
) -> [u8; 32] {
    let mut mac = <HmacSha256 as Mac>::new_from_slice(file_key).expect("HMAC accepts 32-byte key");
    mac.update(b"kybercall-file-pull-v1:");
    mac.update(transfer_id.as_bytes());
    mac.update(&start_chunk.to_be_bytes());
    let mut out = [0u8; 32];
    out.copy_from_slice(&mac.finalize().into_bytes());
    out
}

/// Constant-time verification of a `/kybercall/file/1` pull request MAC.
pub fn verify_file_pull_mac(
    file_key: &[u8; 32],
    transfer_id: &str,
    start_chunk: u32,
    provided_mac: &[u8],
) -> bool {
    let mut mac = <HmacSha256 as Mac>::new_from_slice(file_key).expect("HMAC accepts 32-byte key");
    mac.update(b"kybercall-file-pull-v1:");
    mac.update(transfer_id.as_bytes());
    mac.update(&start_chunk.to_be_bytes());
    mac.verify_slice(provided_mac).is_ok()
}

/// Computes the SHA-256 digest of a byte slice.
pub fn sha256_digest(bytes: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    let mut out = [0u8; 32];
    out.copy_from_slice(&hasher.finalize());
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn chunk_cipher_roundtrip_and_tamper_rejection() {
        let mat = FileEncryptionMaterial::generate();
        let tid = "transfer-abc-123";
        let pt0 = b"chunk zero payload bytes";
        let pt1 = b"chunk one payload bytes!!";
        let total = (pt0.len() + pt1.len()) as u64;

        let ct0 = encrypt_file_chunk(&mat.file_key, &mat.base_nonce, tid, 0, 2, total, pt0)
            .expect("enc 0");
        let ct1 = encrypt_file_chunk(&mat.file_key, &mat.base_nonce, tid, 1, 2, total, pt1)
            .expect("enc 1");
        assert_ne!(
            derive_chunk_nonce(&mat.base_nonce, 0),
            derive_chunk_nonce(&mat.base_nonce, 1)
        );
        assert_eq!(ct0.len(), pt0.len() + FILE_AUTH_TAG_LEN);

        assert_eq!(
            decrypt_file_chunk(&mat.file_key, &mat.base_nonce, tid, 0, 2, total, &ct0).unwrap(),
            pt0
        );
        assert_eq!(
            decrypt_file_chunk(&mat.file_key, &mat.base_nonce, tid, 1, 2, total, &ct1).unwrap(),
            pt1
        );

        // Reordering chunk 1 into position 0 MUST fail AAD + nonce verification
        assert!(decrypt_file_chunk(&mat.file_key, &mat.base_nonce, tid, 0, 2, total, &ct1).is_err());

        // Truncated total_chunks MUST fail AAD verification
        assert!(decrypt_file_chunk(&mat.file_key, &mat.base_nonce, tid, 0, 1, total, &ct0).is_err());

        // Cross-transfer splicing MUST fail AAD verification
        assert!(
            decrypt_file_chunk(&mat.file_key, &mat.base_nonce, "other-id", 0, 2, total, &ct0)
                .is_err()
        );

        // Single bit flip in ciphertext MUST fail GCM tag
        let mut bad = ct0.clone();
        bad[3] ^= 0x01;
        assert!(decrypt_file_chunk(&mat.file_key, &mat.base_nonce, tid, 0, 2, total, &bad).is_err());

        // Pull request MAC verification
        let mac = compute_file_pull_mac(&mat.file_key, tid, 0);
        assert!(verify_file_pull_mac(&mat.file_key, tid, 0, &mac));
        assert!(!verify_file_pull_mac(&mat.file_key, tid, 1, &mac));
        assert!(!verify_file_pull_mac(&mat.file_key, "wrong-id", 0, &mac));
    }
}
