use std::time::{SystemTime, UNIX_EPOCH};

use libsignal_protocol::{
    DeviceId, GenericSignedPreKey, IdentityKey, IdentityKeyPair, KeyPair, KyberPreKeyId,
    KyberPreKeyRecord, PreKeyBundle, PreKeyId, PreKeyRecord, ProtocolAddress, PublicKey,
    SignedPreKeyId, SignedPreKeyRecord, Timestamp, kem,
};
use rand::{RngCore, TryRngCore, rngs::OsRng};

use crate::error::CryptoResult;

/// Default device ID for single-device v1 endpoints.
pub const DEFAULT_DEVICE_ID: u32 = 1;

/// Initial locally generated Signal identity and PQXDH prekey material.
pub struct GeneratedLocalIdentity {
    pub identity_key_pair: IdentityKeyPair,
    pub registration_id: u32,
    pub signed_pre_key: SignedPreKeyRecord,
    pub kyber_last_resort: KyberPreKeyRecord,
    pub one_time_pre_keys: Vec<PreKeyRecord>,
}

/// Generates a fresh cryptographic identity, EC signed prekey, ML-KEM/Kyber1024
/// last-resort prekey, and a batch of one-time EC prekeys.
pub fn generate_local_identity(one_time_count: u32) -> CryptoResult<GeneratedLocalIdentity> {
    let mut csprng = OsRng.unwrap_err();
    let identity_key_pair = IdentityKeyPair::generate(&mut csprng);
    // Signal registration IDs are 14-bit non-zero integers [1..=16380].
    let registration_id = (csprng.next_u32() % 16380) + 1;

    let signed_pre_key = generate_signed_pre_key(&identity_key_pair, SignedPreKeyId::from(1))?;
    let kyber_last_resort = KyberPreKeyRecord::generate(
        kem::KeyType::Kyber1024,
        KyberPreKeyId::from(1),
        identity_key_pair.private_key(),
    )?;

    let mut one_time_pre_keys = Vec::with_capacity(one_time_count as usize);
    for id in 1..=one_time_count {
        let kp = KeyPair::generate(&mut csprng);
        one_time_pre_keys.push(PreKeyRecord::new(PreKeyId::from(id), &kp));
    }

    Ok(GeneratedLocalIdentity {
        identity_key_pair,
        registration_id,
        signed_pre_key,
        kyber_last_resort,
        one_time_pre_keys,
    })
}

/// Generates a new EC SignedPreKey signed by the device's Signal IdentityKey.
pub fn generate_signed_pre_key(
    identity_key_pair: &IdentityKeyPair,
    id: SignedPreKeyId,
) -> CryptoResult<SignedPreKeyRecord> {
    let mut csprng = OsRng.unwrap_err();
    let key_pair = KeyPair::generate(&mut csprng);
    let signature = identity_key_pair
        .private_key()
        .calculate_signature(&key_pair.public_key.serialize(), &mut csprng)
        .map_err(|e| crate::error::CryptoError::InvalidKeyFormat(format!("{e:?}")))?;
    let now_ms = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64;
    Ok(SignedPreKeyRecord::new(
        id,
        Timestamp::from_epoch_millis(now_ms),
        &key_pair,
        &signature,
    ))
}

/// Generates a new post-quantum Kyber1024 prekey signed by the device's IdentityKey.
pub fn generate_kyber_pre_key(
    identity_key_pair: &IdentityKeyPair,
    id: KyberPreKeyId,
) -> CryptoResult<KyberPreKeyRecord> {
    Ok(KyberPreKeyRecord::generate(
        kem::KeyType::Kyber1024,
        id,
        identity_key_pair.private_key(),
    )?)
}

/// Generates a batch of fresh one-time EC prekeys starting at `start_id`.
pub fn generate_one_time_pre_keys(start_id: u32, count: u32) -> Vec<PreKeyRecord> {
    let mut csprng = OsRng.unwrap_err();
    (start_id..start_id.saturating_add(count))
        .map(|id| {
            let kp = KeyPair::generate(&mut csprng);
            PreKeyRecord::new(PreKeyId::from(id), &kp)
        })
        .collect()
}

/// Derives a canonical Signal `ProtocolAddress` from a serialized public `IdentityKey`.
pub fn protocol_address_for_identity(
    identity_key: &IdentityKey,
    device_id: u32,
) -> CryptoResult<ProtocolAddress> {
    let peer_id = peer_id_from_identity_key(identity_key);
    let dev = DeviceId::new(device_id.clamp(1, 127) as u8)
        .map_err(|e| crate::error::CryptoError::InvalidKeyFormat(format!("{e:?}")))?;
    Ok(ProtocolAddress::new(peer_id, dev))
}

/// Canonical hex peer ID string derived from a Signal `IdentityKey`.
pub fn peer_id_from_identity_key(identity_key: &IdentityKey) -> String {
    hex::encode(identity_key.serialize())
}

/// Builds a PQXDH `PreKeyBundle` from raw wire components.
#[allow(clippy::too_many_arguments)]
pub fn build_pre_key_bundle(
    registration_id: u32,
    device_id: u32,
    one_time_pre_key: Option<(u32, &[u8])>,
    signed_pre_key_id: u32,
    signed_pre_key_public: &[u8],
    signed_pre_key_signature: Vec<u8>,
    kyber_pre_key_id: u32,
    kyber_pre_key_public: &[u8],
    kyber_pre_key_signature: Vec<u8>,
    identity_key_bytes: &[u8],
) -> CryptoResult<PreKeyBundle> {
    let dev = DeviceId::new(device_id.clamp(1, 127) as u8)
        .map_err(|e| crate::error::CryptoError::InvalidKeyFormat(format!("{e:?}")))?;
    let opt_ec = match one_time_pre_key {
        Some((id, bytes)) => Some((
            PreKeyId::from(id),
            PublicKey::deserialize(bytes)
                .map_err(|e| crate::error::CryptoError::InvalidKeyFormat(format!("{e:?}")))?,
        )),
        None => None,
    };
    let signed_pub = PublicKey::deserialize(signed_pre_key_public)
        .map_err(|e| crate::error::CryptoError::InvalidKeyFormat(format!("{e:?}")))?;
    let kyber_pub = kem::PublicKey::deserialize(kyber_pre_key_public)?;
    let identity_key = IdentityKey::decode(identity_key_bytes)?;

    Ok(PreKeyBundle::new(
        registration_id,
        dev,
        opt_ec,
        SignedPreKeyId::from(signed_pre_key_id),
        signed_pub,
        signed_pre_key_signature,
        KyberPreKeyId::from(kyber_pre_key_id),
        kyber_pub,
        kyber_pre_key_signature,
        identity_key,
    )?)
}
