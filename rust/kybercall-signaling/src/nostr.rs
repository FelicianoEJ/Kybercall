use std::time::{Duration, SystemTime, UNIX_EPOCH};

use async_trait::async_trait;
use base64::{Engine as _, engine::general_purpose::STANDARD};
use futures_util::{SinkExt, StreamExt};
use k256::schnorr::{Signature, SigningKey, VerifyingKey, signature::Signer, signature::Verifier};
use prost::Message;
use rand::{RngCore, TryRngCore, rngs::OsRng};
use kybercall_storage::{SignalingBackendKind, SignalingEndpoint};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio_tungstenite::tungstenite::Message as WsMessage;

use crate::error::{SignalingError, SignalingResult};
use crate::network::{EndpointProbeResult, install_rustls_ring_provider};
use crate::proto::WireEnvelope;

/// Ephemeral Nostr event kind carrying opaque Signal ciphertexts with zero persistent social graph.
pub const NOSTR_EPHEMERAL_SIGNAL_KIND: u16 = 21059;

/// Pluggable async signaling provider abstraction allowing users to configure any mix of
/// Nostr relays, custom generic WebSocket relays, or future transports at runtime.
#[async_trait]
pub trait SignalingProvider: Send + Sync {
    fn endpoint_id(&self) -> &str;
    fn kind(&self) -> SignalingBackendKind;
    fn url(&self) -> &str;

    /// Publishes an encrypted `WireEnvelope` tagged under a rotating blinded rendezvous tag.
    async fn publish_envelope(
        &self,
        blinded_tag: &str,
        envelope: &WireEnvelope,
    ) -> SignalingResult<()>;

    /// Runs a live connectivity/latency check for this backend.
    async fn health_check(&self, timeout: Duration) -> EndpointProbeResult;
}

/// NIP-01 Nostr event signed with a fresh one-time ephemeral secp256k1 keypair per envelope.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct EphemeralNostrEvent {
    pub id: String,
    pub pubkey: String,
    pub created_at: u64,
    pub kind: u16,
    pub tags: Vec<Vec<String>>,
    pub content: String,
    pub sig: String,
}

impl EphemeralNostrEvent {
    /// Constructs and Schnorr-signs a fresh ephemeral Nostr event wrapping `envelope` under `blinded_tag`.
    pub fn wrap_envelope(blinded_tag: &str, envelope: &WireEnvelope) -> SignalingResult<Self> {
        let mut sk_bytes = [0u8; 32];
        OsRng.unwrap_err().fill_bytes(&mut sk_bytes);
        let signing_key = SigningKey::from_bytes((&sk_bytes).into())
            .map_err(|e| SignalingError::Relay(format!("ephemeral key gen: {e}")))?;
        let pubkey_hex = hex::encode(signing_key.verifying_key().to_bytes());

        let created_at = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();
        let tags = vec![vec!["t".to_string(), blinded_tag.to_string()]];
        let content = STANDARD.encode(envelope.encode_to_vec());

        // NIP-01 canonical commitment: sha256(json([0, pubkey, created_at, kind, tags, content]))
        let canonical = serde_json::json!([
            0,
            pubkey_hex,
            created_at,
            NOSTR_EPHEMERAL_SIGNAL_KIND,
            tags,
            content
        ])
        .to_string();
        let digest = Sha256::digest(canonical.as_bytes());
        let id_hex = hex::encode(digest);

        let sig: Signature = signing_key.sign(&digest);
        let sig_hex = hex::encode(sig.to_bytes());

        Ok(Self {
            id: id_hex,
            pubkey: pubkey_hex,
            created_at,
            kind: NOSTR_EPHEMERAL_SIGNAL_KIND,
            tags,
            content,
            sig: sig_hex,
        })
    }

    /// Verifies the NIP-01 event ID hash + BIP-340 Schnorr signature and extracts the `WireEnvelope`.
    pub fn verify_and_unwrap(&self) -> SignalingResult<WireEnvelope> {
        let canonical = serde_json::json!([
            0,
            self.pubkey,
            self.created_at,
            self.kind,
            self.tags,
            self.content
        ])
        .to_string();
        let digest = Sha256::digest(canonical.as_bytes());
        if hex::encode(digest) != self.id {
            return Err(SignalingError::Relay("Nostr event ID digest mismatch".into()));
        }

        let pk_bytes = hex::decode(&self.pubkey)
            .map_err(|e| SignalingError::Relay(format!("bad pubkey hex: {e}")))?;
        let pk_arr: [u8; 32] = pk_bytes
            .try_into()
            .map_err(|_| SignalingError::Relay("pubkey must be 32 bytes".into()))?;
        let vk = VerifyingKey::from_bytes((&pk_arr).into())
            .map_err(|e| SignalingError::Relay(format!("bad schnorr pubkey: {e}")))?;
        let sig_bytes = hex::decode(&self.sig)
            .map_err(|e| SignalingError::Relay(format!("bad sig hex: {e}")))?;
        let sig = Signature::try_from(sig_bytes.as_slice())
            .map_err(|e| SignalingError::Relay(format!("bad schnorr sig: {e}")))?;
        vk.verify(&digest, &sig)
            .map_err(|_| SignalingError::Relay("invalid Schnorr signature".into()))?;

        let raw = STANDARD
            .decode(&self.content)
            .map_err(|e| SignalingError::Relay(format!("bad base64 envelope: {e}")))?;
        WireEnvelope::decode(raw.as_slice()).map_err(|e| SignalingError::Protobuf(e.to_string()))
    }
}

/// User-configured Nostr `wss://` relay provider.
pub struct NostrRelayProvider {
    endpoint: SignalingEndpoint,
}

impl NostrRelayProvider {
    pub fn new(endpoint: SignalingEndpoint) -> Self {
        Self { endpoint }
    }
}

#[async_trait]
impl SignalingProvider for NostrRelayProvider {
    fn endpoint_id(&self) -> &str {
        &self.endpoint.id
    }

    fn kind(&self) -> SignalingBackendKind {
        SignalingBackendKind::NostrRelay
    }

    fn url(&self) -> &str {
        &self.endpoint.url
    }

    async fn publish_envelope(
        &self,
        blinded_tag: &str,
        envelope: &WireEnvelope,
    ) -> SignalingResult<()> {
        install_rustls_ring_provider();
        let event = EphemeralNostrEvent::wrap_envelope(blinded_tag, envelope)?;
        let msg = serde_json::json!(["EVENT", event]).to_string();
        let req = crate::network::build_ws_client_request(
            &self.endpoint.url,
            &self.endpoint.custom_headers,
        )?;

        let (mut ws, _) = tokio::time::timeout(
            Duration::from_secs(6),
            tokio_tungstenite::connect_async(req),
        )
        .await
        .map_err(|_| SignalingError::Relay(format!("connect timeout to {}", self.endpoint.url)))?
        .map_err(|e| SignalingError::Relay(format!("ws connect failed: {e}")))?;

        ws.send(WsMessage::Text(msg.into()))
            .await
            .map_err(|e| SignalingError::Relay(format!("ws send failed: {e}")))?;

        // Wait briefly for relay OK ack (best-effort)
        let _ = tokio::time::timeout(Duration::from_secs(2), ws.next()).await;
        let _ = ws.close(None).await;
        Ok(())
    }

    async fn health_check(&self, timeout: Duration) -> EndpointProbeResult {
        crate::network::probe_endpoint_url_with_options(
            &self.endpoint.url,
            Some(SignalingBackendKind::NostrRelay),
            None,
            None,
            &self.endpoint.custom_headers,
            None,
            timeout,
        )
        .await
    }
}

/// Extensible generic zero-knowledge WebSocket relay provider for self-hosted lightweight relays.
pub struct CustomWsRelayProvider {
    endpoint: SignalingEndpoint,
}

impl CustomWsRelayProvider {
    pub fn new(endpoint: SignalingEndpoint) -> Self {
        Self { endpoint }
    }
}

#[async_trait]
impl SignalingProvider for CustomWsRelayProvider {
    fn endpoint_id(&self) -> &str {
        &self.endpoint.id
    }

    fn kind(&self) -> SignalingBackendKind {
        SignalingBackendKind::CustomWebSocketRelay
    }

    fn url(&self) -> &str {
        &self.endpoint.url
    }

    async fn publish_envelope(
        &self,
        blinded_tag: &str,
        envelope: &WireEnvelope,
    ) -> SignalingResult<()> {
        install_rustls_ring_provider();
        let payload = serde_json::json!({
            "op": "pub",
            "tag": blinded_tag,
            "data": STANDARD.encode(envelope.encode_to_vec()),
        })
        .to_string();
        let req = crate::network::build_ws_client_request(
            &self.endpoint.url,
            &self.endpoint.custom_headers,
        )?;

        let (mut ws, _) = tokio::time::timeout(
            Duration::from_secs(6),
            tokio_tungstenite::connect_async(req),
        )
        .await
        .map_err(|_| SignalingError::Relay(format!("connect timeout to {}", self.endpoint.url)))?
        .map_err(|e| SignalingError::Relay(format!("ws connect failed: {e}")))?;

        ws.send(WsMessage::Text(payload.into()))
            .await
            .map_err(|e| SignalingError::Relay(format!("ws send failed: {e}")))?;
        let _ = ws.close(None).await;
        Ok(())
    }

    async fn health_check(&self, timeout: Duration) -> EndpointProbeResult {
        crate::network::probe_endpoint_url_with_options(
            &self.endpoint.url,
            Some(SignalingBackendKind::CustomWebSocketRelay),
            None,
            None,
            &self.endpoint.custom_headers,
            None,
            timeout,
        )
        .await
    }
}

/// Instantiates runtime `SignalingProvider`s from a user's `NetworkProfile` endpoints.
pub fn build_signaling_providers(
    endpoints: &[SignalingEndpoint],
) -> Vec<Box<dyn SignalingProvider>> {
    endpoints
        .iter()
        .filter(|ep| ep.enabled)
        .filter_map(|ep| match ep.kind {
            SignalingBackendKind::NostrRelay => {
                Some(Box::new(NostrRelayProvider::new(ep.clone())) as Box<dyn SignalingProvider>)
            }
            SignalingBackendKind::CustomWebSocketRelay => {
                Some(Box::new(CustomWsRelayProvider::new(ep.clone())) as Box<dyn SignalingProvider>)
            }
            SignalingBackendKind::DirectPeerOnly => None,
        })
        .collect()
}
