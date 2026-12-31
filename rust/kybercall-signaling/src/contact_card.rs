use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use libsignal_protocol::{GenericSignedPreKey, IdentityKey, KyberPreKeyRecord, PreKeyBundle, SignedPreKeyRecord};
use prost::Message;
use sha2::{Digest, Sha256};
use url::Url;

use kybercall_crypto::build_pre_key_bundle;
use kybercall_storage::{ContactRecord, LocalDeviceRecord, TrustState};

use crate::error::{SignalingError, SignalingResult};
use crate::proto::{ContactCardProto, KyberPreKeyProto};

/// Parsed serverless out-of-band pairing card.
#[derive(Clone, Debug)]
pub struct ParsedContactCard {
    pub display_name: String,
    pub identity_key: Vec<u8>,
    pub peer_id: String,
    pub registration_id: u32,
    pub device_id: u32,
    pub iroh_endpoint_id: [u8; 32],
    pub signed_prekey_id: u32,
    pub signed_prekey_public: Vec<u8>,
    pub signed_prekey_signature: Vec<u8>,
    pub kyber_prekey: Option<(u32, Vec<u8>, Vec<u8>)>,
    pub kyber_prekey_sha256: Vec<u8>,
    pub relay_hints: Vec<String>,
    pub pair_tag_secret: [u8; 32],
}

impl ParsedContactCard {
    /// Builds a `libsignal` PQXDH `PreKeyBundle` if the full Kyber1024 prekey is embedded
    /// (offline pairing card) or has been fetched & hash-verified.
    pub fn to_pre_key_bundle(&self) -> SignalingResult<PreKeyBundle> {
        let Some((k_id, k_pub, k_sig)) = &self.kyber_prekey else {
            return Err(SignalingError::InvalidContactCard(
                "compact contact card requires fetching full Kyber prekey first".into(),
            ));
        };
        if !self.kyber_prekey_sha256.is_empty() {
            let actual = Sha256::digest(k_pub);
            if actual.as_slice() != self.kyber_prekey_sha256.as_slice() {
                return Err(SignalingError::InvalidContactCard(
                    "Kyber prekey SHA-256 digest mismatch".into(),
                ));
            }
        }
        Ok(build_pre_key_bundle(
            self.registration_id,
            self.device_id,
            None,
            self.signed_prekey_id,
            &self.signed_prekey_public,
            self.signed_prekey_signature.clone(),
            *k_id,
            k_pub,
            k_sig.clone(),
            &self.identity_key,
        )?)
    }

    /// Converts this pairing card into a persisted `ContactRecord`.
    pub fn to_contact_record(&self, alias_override: Option<&str>, now_ms: i64) -> ContactRecord {
        let alias = alias_override
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(if self.display_name.is_empty() {
                &self.peer_id[..12.min(self.peer_id.len())]
            } else {
                &self.display_name
            })
            .to_string();

        ContactRecord {
            peer_id: self.peer_id.clone(),
            alias,
            identity_key: self.identity_key.clone(),
            registration_id: self.registration_id,
            device_id: self.device_id,
            iroh_endpoint_id: self.iroh_endpoint_id,
            trust_state: TrustState::Unverified,
            relay_hints: self.relay_hints.clone(),
            pair_tag_secret: self.pair_tag_secret,
            created_at_ms: now_ms,
            last_verified_at_ms: None,
            preferred_photo_quality: 0,
        }
    }
}

/// Exports the local device's pairing card as a `kybercall://pair?v=1&d=...` URI.
/// When `compact == true`, omits the 1568B Kyber key and pins its SHA-256 digest for fast QR scan.
/// When `compact == false`, embeds the full Kyber1024 public key for 100% air-gapped pairing.
pub fn export_contact_card_uri(
    local: &LocalDeviceRecord,
    iroh_endpoint_id: [u8; 32],
    signed_prekey: &SignedPreKeyRecord,
    kyber_prekey: &KyberPreKeyRecord,
    relay_hints: Vec<String>,
    pair_tag_secret: [u8; 32],
    compact: bool,
) -> SignalingResult<String> {
    let spk_id: u32 = signed_prekey
        .id()
        .map_err(|e| SignalingError::InvalidContactCard(e.to_string()))?
        .into();
    let spk_pub = signed_prekey
        .public_key()
        .map_err(|e| SignalingError::InvalidContactCard(e.to_string()))?
        .serialize()
        .to_vec();
    let spk_sig = signed_prekey
        .signature()
        .map_err(|e| SignalingError::InvalidContactCard(e.to_string()))?
        .to_vec();

    let kpk_id: u32 = kyber_prekey
        .id()
        .map_err(|e| SignalingError::InvalidContactCard(e.to_string()))?
        .into();
    let kpk_pub = kyber_prekey
        .public_key()
        .map_err(|e| SignalingError::InvalidContactCard(e.to_string()))?
        .serialize()
        .to_vec();
    let kpk_sig = kyber_prekey
        .signature()
        .map_err(|e| SignalingError::InvalidContactCard(e.to_string()))?
        .to_vec();
    let kpk_hash = Sha256::digest(&kpk_pub).to_vec();

    let proto = ContactCardProto {
        version: 1,
        display_name: local.display_name.clone(),
        identity_key: local.identity_public_key.clone(),
        registration_id: local.registration_id,
        device_id: local.device_id,
        iroh_endpoint_id: iroh_endpoint_id.to_vec(),
        signed_prekey_id: spk_id,
        signed_prekey_public: spk_pub,
        signed_prekey_signature: spk_sig,
        kyber_prekey: if compact {
            None
        } else {
            Some(KyberPreKeyProto {
                key_id: kpk_id,
                public_key: kpk_pub,
                signature: kpk_sig,
            })
        },
        kyber_prekey_sha256: kpk_hash,
        relay_hints,
        pair_tag_secret: pair_tag_secret.to_vec(),
    };

    let bytes = proto.encode_to_vec();
    let encoded = URL_SAFE_NO_PAD.encode(bytes);
    Ok(format!("kybercall://pair?v=1&d={encoded}"))
}

/// Parses and validates a `kybercall://pair?v=1&d=...` contact pairing URI.
pub fn parse_contact_card_uri(uri: &str) -> SignalingResult<ParsedContactCard> {
    let trimmed = uri.trim();
    let parsed = Url::parse(trimmed)
        .map_err(|e| SignalingError::InvalidContactCard(format!("invalid URI: {e}")))?;
    if parsed.scheme() != "kybercall" {
        return Err(SignalingError::InvalidContactCard(
            "expected kybercall:// URI scheme".into(),
        ));
    }
    let data = parsed
        .query_pairs()
        .find(|(k, _)| k == "d")
        .map(|(_, v)| v.into_owned())
        .ok_or_else(|| SignalingError::InvalidContactCard("missing 'd' parameter".into()))?;
    let bytes = URL_SAFE_NO_PAD
        .decode(data)
        .map_err(|e| SignalingError::InvalidContactCard(format!("bad base64url: {e}")))?;
    let proto = ContactCardProto::decode(bytes.as_slice())
        .map_err(|e| SignalingError::Protobuf(e.to_string()))?;

    if proto.version != 1 {
        return Err(SignalingError::InvalidContactCard(format!(
            "unsupported contact card version {}",
            proto.version
        )));
    }
    let identity_key = IdentityKey::decode(&proto.identity_key)
        .map_err(|e| SignalingError::InvalidContactCard(format!("bad identity key: {e}")))?;
    if proto.iroh_endpoint_id.len() != 32 {
        return Err(SignalingError::InvalidContactCard(
            "iroh_endpoint_id must be 32 bytes".into(),
        ));
    }
    let mut iroh_endpoint_id = [0u8; 32];
    iroh_endpoint_id.copy_from_slice(&proto.iroh_endpoint_id);

    let mut pair_tag_secret = [0u8; 32];
    if proto.pair_tag_secret.len() == 32 {
        pair_tag_secret.copy_from_slice(&proto.pair_tag_secret);
    }

    let kyber_prekey = proto
        .kyber_prekey
        .map(|k| (k.key_id, k.public_key, k.signature));

    Ok(ParsedContactCard {
        display_name: proto.display_name,
        identity_key: proto.identity_key,
        peer_id: kybercall_crypto::peer_id_from_identity_key(&identity_key),
        registration_id: proto.registration_id,
        device_id: proto.device_id.max(1),
        iroh_endpoint_id,
        signed_prekey_id: proto.signed_prekey_id,
        signed_prekey_public: proto.signed_prekey_public,
        signed_prekey_signature: proto.signed_prekey_signature,
        kyber_prekey,
        kyber_prekey_sha256: proto.kyber_prekey_sha256,
        relay_hints: proto.relay_hints,
        pair_tag_secret,
    })
}
