use libsignal_protocol::{Fingerprint, IdentityKey};

use crate::error::CryptoResult;
use crate::identity::peer_id_from_identity_key;

/// Official Signal Safety Number parameters (v2, 5200 SHA-512 iterations).
pub const SAFETY_NUMBER_VERSION: u32 = 2;
pub const SAFETY_NUMBER_ITERATIONS: u32 = 5200;

/// Human-verifiable 60-digit Safety Number and scannable QR representation.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SafetyNumber {
    /// Raw 60 digits (no whitespace).
    pub digits: String,
    /// Formatted as 12 space-separated 5-digit groups for screen display.
    pub formatted: String,
    /// Protobuf-encoded `ScannableFingerprint` bytes embedded into QR codes.
    pub scannable_bytes: Vec<u8>,
}

/// Computes the symmetric Signal Safety Number between `local_key` and `remote_key`.
/// Both sides obtain the exact same 60-digit display string.
pub fn compute_safety_number(
    local_key: &IdentityKey,
    remote_key: &IdentityKey,
) -> CryptoResult<SafetyNumber> {
    let local_id = peer_id_from_identity_key(local_key);
    let remote_id = peer_id_from_identity_key(remote_key);

    let fp = Fingerprint::new(
        SAFETY_NUMBER_VERSION,
        SAFETY_NUMBER_ITERATIONS,
        local_id.as_bytes(),
        local_key,
        remote_id.as_bytes(),
        remote_key,
    )
    .map_err(|e| crate::error::CryptoError::Fingerprint(format!("{e:?}")))?;

    let digits = fp
        .display_string()
        .map_err(|e| crate::error::CryptoError::Fingerprint(format!("{e:?}")))?;
    let formatted = format_safety_digits(&digits);
    let scannable_bytes = fp
        .scannable
        .serialize()
        .map_err(|e| crate::error::CryptoError::Fingerprint(format!("{e:?}")))?;

    Ok(SafetyNumber {
        digits,
        formatted,
        scannable_bytes,
    })
}

/// Verifies a peer's scanned `ScannableFingerprint` QR bytes against our computed Safety Number.
pub fn verify_scannable_safety_number(
    local_key: &IdentityKey,
    remote_key: &IdentityKey,
    scanned_bytes: &[u8],
) -> CryptoResult<bool> {
    let local_id = peer_id_from_identity_key(local_key);
    let remote_id = peer_id_from_identity_key(remote_key);

    let fp = Fingerprint::new(
        SAFETY_NUMBER_VERSION,
        SAFETY_NUMBER_ITERATIONS,
        local_id.as_bytes(),
        local_key,
        remote_id.as_bytes(),
        remote_key,
    )
    .map_err(|e| crate::error::CryptoError::Fingerprint(format!("{e:?}")))?;

    fp.scannable
        .compare(scanned_bytes)
        .map_err(|e| crate::error::CryptoError::Fingerprint(format!("{e:?}")))
}

fn format_safety_digits(raw: &str) -> String {
    raw.as_bytes()
        .chunks(5)
        .map(|chunk| std::str::from_utf8(chunk).unwrap_or_default())
        .collect::<Vec<_>>()
        .join(" ")
}
