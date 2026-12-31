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
    /// Advisory peer incoming photo quality preference (0=NoPref, 1=Standard, 2=High, 3=Original).
    #[serde(default)]
    pub preferred_photo_quality: u32,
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

/// Delivery lifecycle state of an E2EE Signal chat message.
#[derive(Copy, Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum ChatDeliveryState {
    Sending,
    Sent,
    Delivered,
    Failed,
}

impl ChatDeliveryState {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Sending => "sending",
            Self::Sent => "sent",
            Self::Delivered => "delivered",
            Self::Failed => "failed",
        }
    }

    pub fn from_db(value: &str) -> Self {
        match value {
            "sending" => Self::Sending,
            "sent" => Self::Sent,
            "delivered" => Self::Delivered,
            _ => Self::Failed,
        }
    }
}

/// Lifecycle state of an E2EE chunked file transfer over `/kybercall/file/1`.
#[derive(Copy, Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum FileTransferStatus {
    Offered,
    Downloading,
    Completed,
    Failed,
}

impl FileTransferStatus {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Offered => "offered",
            Self::Downloading => "downloading",
            Self::Completed => "completed",
            Self::Failed => "failed",
        }
    }

    pub fn from_db(value: &str) -> Self {
        match value {
            "offered" => Self::Offered,
            "downloading" => Self::Downloading,
            "completed" => Self::Completed,
            _ => Self::Failed,
        }
    }
}

/// Persisted metadata and per-file AES-256-GCM key for a chunked E2EE file transfer.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FileTransferRecord {
    pub transfer_id: String,
    pub message_id: String,
    pub peer_id: String,
    pub group_id: Option<String>,
    pub outgoing: bool,
    pub file_name: String,
    pub mime_type: String,
    pub total_bytes: u64,
    pub chunk_size: u32,
    pub total_chunks: u32,
    pub completed_chunks: u32,
    pub file_key: [u8; 32],
    pub file_nonce: [u8; 12],
    pub file_sha256: [u8; 32],
    pub preview_jpeg: Option<Vec<u8>>,
    pub status: FileTransferStatus,
    pub created_at_ms: i64,
}

/// Persisted end-to-end encrypted 1:1 chat message stored inside SQLCipher.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChatMessageRecord {
    pub message_id: String,
    pub peer_id: String,
    pub outgoing: bool,
    pub text_utf8: String,
    pub sent_at_ms: i64,
    pub delivery_state: ChatDeliveryState,
    pub read_at_ms: Option<i64>,
    pub attachment_name: Option<String>,
    pub attachment_mime: Option<String>,
    pub attachment_size: Option<u64>,
    pub voice_duration_ms: Option<u32>,
    #[serde(default)]
    pub file_transfer_id: Option<String>,
    #[serde(default)]
    pub file_transfer_status: Option<String>,
    #[serde(default)]
    pub file_preview_jpeg: Option<Vec<u8>>,
}

/// Encrypted binary attachment payload stored in SQLCipher alongside its parent message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ChatAttachmentRecord {
    pub message_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
    pub voice_duration_ms: Option<u32>,
    pub data: Vec<u8>,
}

/// Compact per-contact chat preview and unread counter for the contacts list.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChatThreadSummary {
    pub peer_id: String,
    pub last_message: String,
    pub last_message_at_ms: i64,
    pub unread_count: u32,
}

/// Persisted serverless E2EE group chat summary & membership record.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct GroupChatRecord {
    pub group_id: String,
    pub name: String,
    pub member_peer_ids: Vec<String>,
    pub created_at_ms: i64,
    pub updated_at_ms: i64,
    pub last_message: String,
    pub last_message_at_ms: i64,
    pub unread_count: u32,
}

/// Persisted end-to-end encrypted group chat message (pairwise Signal PQXDH fan-out).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct GroupMessageRecord {
    pub message_id: String,
    pub group_id: String,
    pub sender_peer_id: String,
    pub sender_alias: String,
    pub outgoing: bool,
    pub text_utf8: String,
    pub sent_at_ms: i64,
    pub delivery_state: ChatDeliveryState,
    pub read_at_ms: Option<i64>,
    pub attachment_name: Option<String>,
    pub attachment_mime: Option<String>,
    pub attachment_size: Option<u64>,
    pub voice_duration_ms: Option<u32>,
    #[serde(default)]
    pub file_transfer_id: Option<String>,
    #[serde(default)]
    pub file_transfer_status: Option<String>,
    #[serde(default)]
    pub file_preview_jpeg: Option<Vec<u8>>,
}

/// Queued asynchronous delivery entry for an offline peer (1:1 or group message/voice note).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct PendingDeliveryRecord {
    pub queue_id: String,
    pub target_peer_id: String,
    pub message_id: String,
    pub group_id: Option<String>,
    pub created_at_ms: i64,
}

/// Authentication strategy used when connecting to an Iroh relay server.
#[derive(Copy, Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum RelayAuthMode {
    /// Open or IP-allowlisted relay requiring no client authorization header.
    #[default]
    None,
    /// Iroh Services project API key (`services...` or Ed25519 PEM) used locally on-device
    /// to mint an endpoint-bound RCAN `RelayCap::Use` bearer token (key is never sent over wire).
    IrohServicesApiKey,
    /// Static `Authorization: Bearer <token>` credential sent on the relay WebSocket upgrade.
    BearerToken,
}

/// User-configurable Iroh relay endpoint with optional authentication and QUIC discovery port.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct RelayServer {
    pub url: String,
    pub name: String,
    pub enabled: bool,
    #[serde(default)]
    pub auth_mode: RelayAuthMode,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub auth_secret: Option<String>,
    /// Optional QUIC Address Discovery (QAD) UDP port override.
    /// `None` uses the default port (7842); `Some(0)` disables QAD (HTTPS-only relay).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub quic_port: Option<u16>,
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

/// Arbitrary HTTP request header pair (e.g. `Authorization`, `X-API-Key`) for custom signaling relays.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct HttpHeaderEntry {
    pub name: String,
    pub value: String,
}

/// User-configured signaling or ringing relay server.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SignalingEndpoint {
    pub id: String,
    pub kind: SignalingBackendKind,
    pub url: String,
    pub label: String,
    pub enabled: bool,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub custom_headers: Vec<HttpHeaderEntry>,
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

    /// Validates all URLs, relay auth fields, custom HTTP headers, and configuration invariants
    /// before persisting or hot-reloading.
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
                    validate_relay_server(r)?;
                }
                if self.force_relay_only && !relays.iter().any(|r| r.enabled) {
                    return Err(StorageError::InvalidNetworkProfile(
                        "force_relay_only requires at least one enabled custom Iroh relay".into(),
                    ));
                }
            }
            IrohRelayPolicy::DefaultPlusCustom { relays } => {
                for r in relays {
                    validate_relay_server(r)?;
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
            for hdr in &ep.custom_headers {
                validate_http_header(hdr)?;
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

    /// Returns a copy of this profile with all relay secrets and sensitive signaling auth headers
    /// stripped so it can be shared publicly without leaking API keys or bearer tokens.
    pub fn redacted_for_sharing(&self) -> Self {
        let redact_relays = |relays: &[RelayServer]| -> Vec<RelayServer> {
            relays
                .iter()
                .map(|r| RelayServer {
                    url: r.url.clone(),
                    name: r.name.clone(),
                    enabled: r.enabled,
                    auth_mode: RelayAuthMode::None,
                    auth_secret: None,
                    quic_port: r.quic_port,
                })
                .collect()
        };
        let iroh_relay_policy = match &self.iroh_relay_policy {
            IrohRelayPolicy::Disabled => IrohRelayPolicy::Disabled,
            IrohRelayPolicy::CustomOnly { relays } => IrohRelayPolicy::CustomOnly {
                relays: redact_relays(relays),
            },
            IrohRelayPolicy::DefaultPlusCustom { relays } => IrohRelayPolicy::DefaultPlusCustom {
                relays: redact_relays(relays),
            },
        };
        let signaling_endpoints = self
            .signaling_endpoints
            .iter()
            .map(|ep| SignalingEndpoint {
                id: ep.id.clone(),
                kind: ep.kind,
                url: ep.url.clone(),
                label: ep.label.clone(),
                enabled: ep.enabled,
                custom_headers: ep
                    .custom_headers
                    .iter()
                    .filter(|h| !is_sensitive_header_name(&h.name))
                    .cloned()
                    .collect(),
            })
            .collect();
        Self {
            id: self.id.clone(),
            name: self.name.clone(),
            iroh_relay_policy,
            discovery: self.discovery.clone(),
            signaling_endpoints,
            force_relay_only: self.force_relay_only,
            socks5_proxy: self.socks5_proxy.clone(),
        }
    }

    /// Returns true if any relay or signaling endpoint in this profile carries authentication secrets.
    pub fn contains_secrets(&self) -> bool {
        let has_relay_secret = match &self.iroh_relay_policy {
            IrohRelayPolicy::Disabled => false,
            IrohRelayPolicy::CustomOnly { relays }
            | IrohRelayPolicy::DefaultPlusCustom { relays } => relays.iter().any(|r| {
                r.auth_mode != RelayAuthMode::None
                    || r.auth_secret.as_deref().is_some_and(|s| !s.trim().is_empty())
            }),
        };
        let has_sig_secret = self.signaling_endpoints.iter().any(|ep| {
            ep.custom_headers
                .iter()
                .any(|h| is_sensitive_header_name(&h.name))
        });
        has_relay_secret || has_sig_secret
    }

    /// Serializes the profile into a portable `kybercall-net://profile?v=1&d=<base64url>` URI
    /// suitable for QR codes or link sharing.
    pub fn to_share_uri(&self) -> StorageResult<String> {
        self.to_share_uri_with_options(true)
    }

    /// Serializes the profile into a portable `kybercall-net://` URI, optionally stripping secrets.
    pub fn to_share_uri_with_options(&self, include_secrets: bool) -> StorageResult<String> {
        let to_export = if include_secrets {
            self.clone()
        } else {
            self.redacted_for_sharing()
        };
        let json = serde_json::to_vec(&to_export)
            .map_err(|e| StorageError::Serialization(e.to_string()))?;
        let encoded = URL_SAFE_NO_PAD.encode(json);
        Ok(format!("kybercall-net://profile?v=1&d={encoded}"))
    }

    /// Parses either a `kybercall-net://profile?v=1&d=...` URI or raw JSON into a validated `NetworkProfile`.
    pub fn from_uri_or_json(input: &str) -> StorageResult<Self> {
        let trimmed = input.trim();
        let profile: Self = if trimmed.starts_with("kybercall-net://") {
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

fn validate_relay_server(relay: &RelayServer) -> StorageResult<()> {
    validate_http_url(&relay.url, "Iroh relay")?;
    if relay.enabled && relay.auth_mode != RelayAuthMode::None {
        let secret = relay.auth_secret.as_deref().map(str::trim).unwrap_or("");
        if secret.is_empty() {
            return Err(StorageError::InvalidNetworkProfile(format!(
                "relay '{}' has auth enabled but no API key or bearer token was provided",
                relay.name
            )));
        }
        let is_pem = relay.auth_mode == RelayAuthMode::IrohServicesApiKey
            && secret.starts_with("-----BEGIN ");
        if !is_pem && (secret.contains('\r') || secret.contains('\n')) {
            return Err(StorageError::InvalidNetworkProfile(format!(
                "relay '{}' auth secret must not contain line breaks",
                relay.name
            )));
        }
    }
    Ok(())
}

fn validate_http_header(hdr: &HttpHeaderEntry) -> StorageResult<()> {
    let name = hdr.name.trim();
    if name.is_empty()
        || name.contains(':')
        || name.contains('\r')
        || name.contains('\n')
        || name.chars().any(|c| c.is_whitespace())
    {
        return Err(StorageError::InvalidNetworkProfile(format!(
            "invalid HTTP header name '{}'",
            hdr.name
        )));
    }
    if hdr.value.contains('\r') || hdr.value.contains('\n') {
        return Err(StorageError::InvalidNetworkProfile(format!(
            "HTTP header '{}' value must not contain line breaks",
            hdr.name
        )));
    }
    Ok(())
}

fn is_sensitive_header_name(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    lower == "authorization"
        || lower == "cookie"
        || lower == "proxy-authorization"
        || lower.contains("api-key")
        || lower.contains("apikey")
        || lower.contains("token")
        || lower.contains("secret")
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
