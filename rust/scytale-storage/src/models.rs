use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::{Deserialize, Serialize};
use url::Url;

use crate::error::{StorageError, StorageResult};

/// Trust verification level for a paired peer's Signal `IdentityKey`.
#[derive(Copy, Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum TrustState {
    Unverified,
    Verified,
    IdentityChanged,
}

impl TrustState {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Unverified => "unverified",
            Self::Verified => "verified",
            Self::IdentityChanged => "identity_changed",
        }
    }

    pub fn from_db(value: &str) -> Self {
        match value {
            "verified" => Self::Verified,
            "identity_changed" => Self::IdentityChanged,
            _ => Self::Unverified,
        }
    }
}

/// Persisted local cryptographic identity metadata (private keys stored in dedicated tables).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocalDeviceRecord {
    pub display_name: String,
    pub registration_id: u32,
    pub device_id: u32,
    pub identity_public_key: Vec<u8>,
    pub iroh_secret_key: [u8; 32],
    pub active_signed_prekey_id: u32,
    pub active_kyber_prekey_id: u32,
    pub next_one_time_prekey_id: u32,
}

/// Persisted paired contact entry.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ContactRecord {
    pub peer_id: String,
    pub alias: String,
    pub identity_key: Vec<u8>,
    pub registration_id: u32,
    pub device_id: u32,
    pub iroh_endpoint_id: [u8; 32],
    pub trust_state: TrustState,
    pub relay_hints: Vec<String>,
    pub pair_tag_secret: [u8; 32],
    pub created_at_ms: i64,
    pub last_verified_at_ms: Option<i64>,
}

/// Persisted call history entry.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct CallLogRecord {
    pub call_id: String,
    pub peer_id: String,
    pub outgoing: bool,
    pub with_video: bool,
    pub started_at_ms: i64,
    pub duration_secs: u64,
    pub outcome: String,
}

/// User-configurable Iroh relay endpoint.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct RelayServer {
    pub url: String,
    pub name: String,
    pub enabled: bool,
}

/// Controls how Iroh uses relay servers at runtime (zero build-time lock-in).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum IrohRelayPolicy {
    /// Direct IP / LAN mDNS only — zero relay servers contacted.
    Disabled,
    /// Only connect through explicitly user-configured relay URLs.
    CustomOnly { relays: Vec<RelayServer> },
    /// Use Iroh's public default relays alongside any additional custom relays.
    DefaultPlusCustom { relays: Vec<RelayServer> },
}

/// Independently toggleable peer-discovery mechanisms.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiscoveryConfig {
    /// Local Wi-Fi / LAN mDNS discovery (zero internet required).
    pub enable_mdns: bool,
    /// Optional custom Pkarr / DNS publisher URL (None = disabled or default).
    pub custom_pkarr_url: Option<String>,
    /// Enable public Pkarr DNS lookup if desired by the user.
    pub enable_public_dns_lookup: bool,
}

impl Default for DiscoveryConfig {
    fn default() -> Self {
        Self {
            enable_mdns: true,
            custom_pkarr_url: None,
            enable_public_dns_lookup: false,
        }
    }
}

/// Pluggable signaling backend kind for runtime extensibility.
#[derive(Copy, Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum SignalingBackendKind {
    /// Public or self-hosted Nostr `wss://` relay carrying ephemeral-key gift-wrapped Signal envelopes.
    NostrRelay,
    /// Generic zero-knowledge `wss://` WebSocket signaling/mailbox endpoint.
    CustomWebSocketRelay,
    /// Direct Iroh QUIC dial only (no external signaling server).
    DirectPeerOnly,
}

/// User-configured signaling or ringing relay server.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SignalingEndpoint {
    pub id: String,
    pub kind: SignalingBackendKind,
    pub url: String,
    pub label: String,
    pub enabled: bool,
}

/// Portable, hot-reloadable network configuration profile stored in SQLCipher.
/// Ships with zero hardcoded relays by default; users can add/edit/import/export any endpoints.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct NetworkProfile {
    pub id: String,
    pub name: String,
    pub iroh_relay_policy: IrohRelayPolicy,
    pub discovery: DiscoveryConfig,
    pub signaling_endpoints: Vec<SignalingEndpoint>,
    /// When true, prevents direct UDP hole-punching to hide the device's IP from peers.
    pub force_relay_only: bool,
    /// Optional SOCKS5 proxy (e.g. `socks5h://127.0.0.1:9050` for Tor/Orbot) for WebSocket signaling.
    pub socks5_proxy: Option<String>,
}

impl NetworkProfile {
    /// Default zero-server profile: local LAN mDNS + direct IP with zero external relays.
    pub fn zero_server_lan_default() -> Self {
        Self {
            id: "default-lan".to_string(),
            name: "Zero-Server (LAN & Direct)".to_string(),
            iroh_relay_policy: IrohRelayPolicy::Disabled,
            discovery: DiscoveryConfig {
                enable_mdns: true,
                custom_pkarr_url: None,
                enable_public_dns_lookup: false,
            },
            signaling_endpoints: Vec::new(),
            force_relay_only: false,
            socks5_proxy: None,
        }
    }

    /// Validates all URLs and configuration invariants before persisting or hot-reloading.
    pub fn validate(&self) -> StorageResult<()> {
        if self.id.trim().is_empty() || self.name.trim().is_empty() {
            return Err(StorageError::InvalidNetworkProfile(
                "profile id and name must be non-empty".into(),
            ));
        }
        match &self.iroh_relay_policy {
            IrohRelayPolicy::Disabled => {
                if self.force_relay_only {
                    return Err(StorageError::InvalidNetworkProfile(
                        "force_relay_only requires at least one enabled Iroh relay".into(),
                    ));
                }
            }
            IrohRelayPolicy::CustomOnly { relays } => {
                for r in relays {
                    validate_http_url(&r.url, "Iroh relay")?;
                }
                if self.force_relay_only && !relays.iter().any(|r| r.enabled) {
                    return Err(StorageError::InvalidNetworkProfile(
                        "force_relay_only requires at least one enabled custom Iroh relay".into(),
                    ));
                }
            }
            IrohRelayPolicy::DefaultPlusCustom { relays } => {
                for r in relays {
                    validate_http_url(&r.url, "Iroh relay")?;
                }
            }
        }
        if let Some(pkarr) = &self.discovery.custom_pkarr_url {
            validate_http_url(pkarr, "Pkarr publisher")?;
        }
        for ep in &self.signaling_endpoints {
            if ep.kind != SignalingBackendKind::DirectPeerOnly {
                validate_ws_url(&ep.url, "Signaling relay")?;
            }
        }
        if let Some(proxy) = &self.socks5_proxy {
            let parsed = Url::parse(proxy).map_err(|e| {
                StorageError::InvalidNetworkProfile(format!("invalid SOCKS5 proxy URL: {e}"))
            })?;
            if parsed.scheme() != "socks5" && parsed.scheme() != "socks5h" {
                return Err(StorageError::InvalidNetworkProfile(
                    "proxy scheme must be socks5:// or socks5h://".into(),
                ));
            }
        }
        Ok(())
    }

    /// Serializes the profile into a portable `scytale-net://profile?v=1&d=<base64url>` URI
    /// suitable for QR codes or link sharing.
    pub fn to_share_uri(&self) -> StorageResult<String> {
        let json = serde_json::to_vec(self)
            .map_err(|e| StorageError::Serialization(e.to_string()))?;
        let encoded = URL_SAFE_NO_PAD.encode(json);
        Ok(format!("scytale-net://profile?v=1&d={encoded}"))
    }

    /// Parses either a `scytale-net://profile?v=1&d=...` URI or raw JSON into a validated `NetworkProfile`.
    pub fn from_uri_or_json(input: &str) -> StorageResult<Self> {
        let trimmed = input.trim();
        let profile: Self = if trimmed.starts_with("scytale-net://") {
            let parsed = Url::parse(trimmed)
                .map_err(|e| StorageError::InvalidNetworkProfile(format!("bad URI: {e}")))?;
            let data = parsed
                .query_pairs()
                .find(|(k, _)| k == "d")
                .map(|(_, v)| v.into_owned())
                .ok_or_else(|| {
                    StorageError::InvalidNetworkProfile("missing 'd' query parameter".into())
                })?;
            let raw = URL_SAFE_NO_PAD
                .decode(data)
                .map_err(|e| StorageError::InvalidNetworkProfile(format!("bad base64url: {e}")))?;
            serde_json::from_slice(&raw)
                .map_err(|e| StorageError::InvalidNetworkProfile(format!("bad JSON payload: {e}")))?
        } else {
            serde_json::from_str(trimmed)
                .map_err(|e| StorageError::InvalidNetworkProfile(format!("bad JSON: {e}")))?
        };
        profile.validate()?;
        Ok(profile)
    }
}

fn validate_http_url(raw: &str, label: &str) -> StorageResult<()> {
    let parsed = Url::parse(raw)
        .map_err(|e| StorageError::InvalidNetworkProfile(format!("invalid {label} URL: {e}")))?;
    if parsed.scheme() != "https" && parsed.scheme() != "http" {
        return Err(StorageError::InvalidNetworkProfile(format!(
            "{label} URL must use https:// or http://"
        )));
    }
    Ok(())
}

fn validate_ws_url(raw: &str, label: &str) -> StorageResult<()> {
    let parsed = Url::parse(raw)
        .map_err(|e| StorageError::InvalidNetworkProfile(format!("invalid {label} URL: {e}")))?;
    if parsed.scheme() != "wss" && parsed.scheme() != "ws" {
        return Err(StorageError::InvalidNetworkProfile(format!(
            "{label} URL must use wss:// or ws://"
        )));
    }
    Ok(())
}
