use std::str::FromStr;
use std::sync::{Arc, Once};
use std::time::{Duration, Instant};

use iroh::address_lookup::{DnsAddressLookup, PkarrPublisher, PkarrResolver};
use iroh::endpoint::{Connection, QuicTransportConfig, presets};
use iroh::{
    Endpoint, EndpointAddr, EndpointId, RelayConfig, RelayMap, RelayMode, RelayUrl, SecretKey,
    Watcher,
};
use iroh_mdns_sd::MdnsAddressLookup;
use iroh_relay::RelayQuicConfig;
use prost::Message;
use kybercall_storage::{
    DiscoveryConfig, HttpHeaderEntry, IrohRelayPolicy, NetworkProfile, RelayAuthMode, RelayServer,
    SignalingBackendKind,
};
use tokio::net::TcpStream;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::header::{HeaderName, HeaderValue};
use tracing::{info, warn};
use url::Url;

use crate::error::{SignalingError, SignalingResult};
use crate::proto::WireEnvelope;
use crate::{CONTROL_ALPN, FILE_TRANSFER_ALPN};

/// Maximum wire envelope frame size on `/kybercall/ctrl/1` (32 MiB, supports uncompressed inline attachments up to 24 MB).
pub const MAX_WIRE_FRAME_BYTES: usize = 32 * 1024 * 1024;

/// Lifetime of locally minted endpoint-scoped Iroh Services relay RCAN tokens (30 days).
const RELAY_TOKEN_TTL: Duration = Duration::from_secs(60 * 60 * 24 * 30);

static RUSTLS_INIT: Once = Once::new();

/// Installs the `ring` rustls crypto provider once per process (works identically on Linux and Android NDK).
#[allow(deprecated)]
pub fn install_rustls_ring_provider() {
    RUSTLS_INIT.call_once(|| {
        let _ = rustls::crypto::ring::default_provider().install_default();
    });
}

/// Live connection and authentication status of an active Iroh home relay.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RelayConnectionStatus {
    pub url: String,
    pub connected: bool,
    pub auth_denied_reason: Option<String>,
    pub protocol_incompatible: bool,
    pub last_error: Option<String>,
}

/// Mints an endpoint-bound `RelayCap::Use` RCAN bearer token locally on-device from an
/// Iroh Services API key (`services...` ticket or OpenSSH Ed25519 PEM private key).
///
/// The project API secret itself is never transmitted over the network — only the scoped,
/// signed capability token bound to `local_endpoint_id` is sent in `Authorization: Bearer ...`.
pub fn mint_iroh_services_relay_token(
    secret_str: &str,
    local_endpoint_id: EndpointId,
) -> SignalingResult<String> {
    let trimmed = secret_str.trim();
    if trimmed.is_empty() {
        return Err(SignalingError::Iroh(
            "Iroh Services API key cannot be empty".into(),
        ));
    }

    let api_token = if trimmed.starts_with("-----BEGIN ") {
        iroh_services::caps::create_api_token_from_openssh_pem(
            trimmed,
            local_endpoint_id,
            RELAY_TOKEN_TTL,
            iroh_services::caps::Caps::relay_use(),
        )
        .map_err(|e| {
            SignalingError::Iroh(format!("invalid OpenSSH Ed25519 private key for relay auth: {e}"))
        })?
    } else {
        let api_secret = iroh_services::ApiSecret::from_str(trimmed).map_err(|e| {
            SignalingError::Iroh(format!(
                "invalid Iroh Services API key (expected 'services...' key from services.iroh.computer): {e}"
            ))
        })?;
        iroh_services::caps::create_api_token_from_secret_key(
            api_secret.secret,
            local_endpoint_id,
            RELAY_TOKEN_TTL,
            iroh_services::caps::Caps::relay_use(),
        )
    };

    let mut token = data_encoding::BASE32_NOPAD.encode(&api_token.encode());
    token.make_ascii_lowercase();
    Ok(token)
}

/// Builds an `iroh::RelayConfig` for a single user-configured `RelayServer`, resolving any
/// authentication credentials and optional QUIC Address Discovery (QAD) UDP port override.
pub fn build_relay_config(
    relay: &RelayServer,
    local_endpoint_id: EndpointId,
) -> SignalingResult<RelayConfig> {
    let parsed = RelayUrl::from_str(relay.url.trim()).map_err(|e| {
        SignalingError::Iroh(format!("invalid relay url '{}': {e}", relay.url))
    })?;
    let quic = match relay.quic_port {
        Some(0) => None,
        Some(port) => Some(RelayQuicConfig::new(port)),
        None => Some(RelayQuicConfig::default()),
    };
    let mut cfg = RelayConfig::new(parsed, quic);

    match relay.auth_mode {
        RelayAuthMode::None => {}
        RelayAuthMode::IrohServicesApiKey => {
            let secret = relay
                .auth_secret
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .ok_or_else(|| {
                    SignalingError::Iroh(format!(
                        "relay '{}' requires an Iroh Services API key",
                        relay.name
                    ))
                })?;
            let minted = mint_iroh_services_relay_token(secret, local_endpoint_id)?;
            cfg = cfg.with_auth_token(minted);
        }
        RelayAuthMode::BearerToken => {
            let raw = relay
                .auth_secret
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .ok_or_else(|| {
                    SignalingError::Iroh(format!(
                        "relay '{}' requires a bearer token",
                        relay.name
                    ))
                })?;
            // Allow users to paste either "<token>" or "Bearer <token>" cleanly
            let clean = raw
                .strip_prefix("Bearer ")
                .or_else(|| raw.strip_prefix("bearer "))
                .map(str::trim)
                .unwrap_or(raw);
            cfg = cfg.with_auth_token(clean.to_string());
        }
    }

    Ok(cfg)
}

/// Exposes the Android `JavaVM` and `ApplicationContext` to Iroh's `n0-dns-resolver` so Iroh can
/// read live Wi-Fi & cellular system DNS servers (including IPv6 NAT64 / DNS64 carriers) via JNI.
///
/// # Safety
/// Both `java_vm` and `application_context` (a JNI global reference) must remain valid for the
/// lifetime of the process, and this function must be called at most once.
#[cfg(target_os = "android")]
pub unsafe fn install_android_jni_context(
    java_vm: *mut std::ffi::c_void,
    application_context: *mut std::ffi::c_void,
) {
    unsafe {
        iroh::dns::install_android_jni_context(java_vm, application_context);
    }
}

/// Returns Iroh's built-in default public relay URLs (used as rendezvous hints when
/// `IrohRelayPolicy::DefaultPlusCustom` is active without Public DNS / Pkarr lookup).
pub fn default_relay_urls() -> Vec<RelayUrl> {
    RelayMode::Default.relay_map().urls::<Vec<_>>()
}

/// Converts a runtime `IrohRelayPolicy` into an `iroh::RelayMode` (including per-relay auth tokens).
///
/// Note: For `Disabled` or an empty `CustomOnly` list we intentionally return
/// `RelayMode::Custom(RelayMap::empty())` instead of `RelayMode::Disabled`. In Iroh 1.7.0,
/// `RelayMode::Disabled` omits `TransportConfig::Relay` at `Endpoint::bind()` time, which prevents
/// any later `endpoint.insert_relay(...)` hot-reload from ever connecting without an app restart.
/// An empty `RelayMap` contacts zero external servers while keeping a dormant `RelayTransport`
/// ready for instant runtime hot-reload.
pub fn relay_mode_from_policy(
    policy: &IrohRelayPolicy,
    local_endpoint_id: EndpointId,
) -> SignalingResult<RelayMode> {
    match policy {
        IrohRelayPolicy::Disabled => Ok(RelayMode::Custom(RelayMap::empty())),
        IrohRelayPolicy::CustomOnly { relays } => {
            let mut configs = Vec::new();
            for relay in relays.iter().filter(|r| r.enabled) {
                configs.push(build_relay_config(relay, local_endpoint_id)?);
            }
            if configs.is_empty() {
                Ok(RelayMode::Custom(RelayMap::empty()))
            } else {
                Ok(RelayMode::Custom(RelayMap::from_iter(configs)))
            }
        }
        IrohRelayPolicy::DefaultPlusCustom { relays } => {
            let map = RelayMode::Default.relay_map();
            for relay in relays.iter().filter(|r| r.enabled) {
                let cfg = build_relay_config(relay, local_endpoint_id)?;
                map.insert(cfg.url.clone(), Arc::new(cfg));
            }
            Ok(RelayMode::Custom(map))
        }
    }
}

/// Builds a live `iroh::Endpoint` configured strictly from the user's runtime `NetworkProfile`.
/// Zero relays are contacted when using the default zero-server LAN profile.
pub async fn build_iroh_endpoint(
    secret_key_bytes: [u8; 32],
    profile: &NetworkProfile,
    extra_alpns: Vec<Vec<u8>>,
) -> SignalingResult<Endpoint> {
    install_rustls_ring_provider();
    profile.validate()?;

    let mut alpns = Vec::with_capacity(1 + extra_alpns.len());
    alpns.push(CONTROL_ALPN.to_vec());
    alpns.extend(extra_alpns);

    let secret_key = SecretKey::from_bytes(&secret_key_bytes);
    let local_id = secret_key.public();
    let relay_mode = relay_mode_from_policy(&profile.iroh_relay_policy, local_id)?;
    let mut transport_builder = QuicTransportConfig::builder();
    if let Ok(idle) = Duration::from_secs(60).try_into() {
        transport_builder = transport_builder.max_idle_timeout(Some(idle));
    }
    let mut builder = Endpoint::builder(presets::Minimal)
        .secret_key(secret_key)
        .alpns(alpns)
        .relay_mode(relay_mode)
        .transport_config(transport_builder.build());

    if profile.discovery.enable_mdns {
        builder = builder.address_lookup(MdnsAddressLookup::builder().service_name("kybercall-v1"));
    }
    if profile.discovery.enable_public_dns_lookup {
        // Mirror presets::N0: publish via Pkarr HTTPS, resolve via HTTPS Pkarr + DNS
        builder = builder
            .address_lookup(PkarrPublisher::n0_dns())
            .address_lookup(PkarrResolver::n0_dns())
            .address_lookup(DnsAddressLookup::n0_dns());
    }
    if let Some(pkarr_url) = &profile.discovery.custom_pkarr_url {
        let parsed = Url::parse(pkarr_url)
            .map_err(|e| SignalingError::Iroh(format!("invalid pkarr url: {e}")))?;
        builder = builder
            .address_lookup(PkarrPublisher::builder(parsed.clone()))
            .address_lookup(PkarrResolver::builder(parsed));
    }

    builder
        .bind()
        .await
        .map_err(|e| SignalingError::Iroh(format!("failed to bind iroh endpoint: {e}")))
}

/// Hot-reloads Iroh relays (including auth token / QAD changes) AND discovery services
/// onto a running endpoint without recreating the process.
pub async fn hot_reload_network_profile(
    endpoint: &Endpoint,
    secret_key_bytes: [u8; 32],
    previous: &NetworkProfile,
    next: &NetworkProfile,
) -> SignalingResult<()> {
    next.validate()?;
    let local_id = endpoint.id();
    let prev_map = relay_mode_from_policy(&previous.iroh_relay_policy, local_id)?.relay_map();
    let next_map = relay_mode_from_policy(&next.iroh_relay_policy, local_id)?.relay_map();

    // Remove relays that disappeared OR whose config (auth token / QAD port) changed
    // so Iroh resets any prior auth-denied backoff loop immediately.
    for url in prev_map.urls::<Vec<_>>() {
        let prev_cfg = prev_map.get(&url);
        let next_cfg = next_map.get(&url);
        if next_cfg.is_none() || prev_cfg != next_cfg {
            endpoint.remove_relay(&url).await;
        }
    }
    for url in next_map.urls::<Vec<_>>() {
        if let Some(next_cfg) = next_map.get(&url) {
            let prev_cfg = prev_map.get(&url);
            if prev_cfg.as_ref() != Some(&next_cfg) {
                endpoint.insert_relay(url.clone(), next_cfg).await;
            }
        }
    }

    if previous.discovery != next.discovery {
        apply_live_discovery(endpoint, secret_key_bytes, &next.discovery)?;
    }

    endpoint.network_change().await;
    info!(
        "hot-reloaded network profile '{}' (relays={}, mdns={}, public_dns={})",
        next.name,
        next_map.len(),
        next.discovery.enable_mdns,
        next.discovery.enable_public_dns_lookup
    );
    Ok(())
}

/// Replaces the running endpoint's dynamic `AddressLookupServices` live without restarting.
fn apply_live_discovery(
    endpoint: &Endpoint,
    secret_key_bytes: [u8; 32],
    discovery: &DiscoveryConfig,
) -> SignalingResult<()> {
    let services = endpoint
        .address_lookup()
        .map_err(|e| SignalingError::Iroh(format!("address_lookup unavailable: {e}")))?;
    services.clear();

    let secret_key = SecretKey::from_bytes(&secret_key_bytes);
    let tls_cfg = endpoint.tls_config().clone();

    if discovery.enable_mdns {
        match MdnsAddressLookup::builder()
            .service_name("kybercall-v1")
            .build(endpoint.id())
        {
            Ok(mdns) => services.add(mdns),
            Err(e) => warn!("failed to hot-add mDNS discovery: {e}"),
        }
    }
    if discovery.enable_public_dns_lookup {
        services.add(PkarrPublisher::n0_dns().build(secret_key.clone(), tls_cfg.clone()));
        services.add(PkarrResolver::n0_dns().build(tls_cfg.clone()));
        services.add(DnsAddressLookup::n0_dns().build());
    }
    if let Some(pkarr_url) = &discovery.custom_pkarr_url {
        let parsed = Url::parse(pkarr_url)
            .map_err(|e| SignalingError::Iroh(format!("invalid pkarr url: {e}")))?;
        services.add(PkarrPublisher::builder(parsed.clone()).build(secret_key, tls_cfg.clone()));
        services.add(PkarrResolver::builder(parsed).build(tls_cfg));
    }
    Ok(())
}

/// Backwards-compatible helper for hot-reloading only the Iroh relay policy.
pub async fn hot_reload_iroh_relays(
    endpoint: &Endpoint,
    previous: &IrohRelayPolicy,
    next: &IrohRelayPolicy,
) -> SignalingResult<()> {
    let local_id = endpoint.id();
    let prev_map = relay_mode_from_policy(previous, local_id)?.relay_map();
    let next_map = relay_mode_from_policy(next, local_id)?.relay_map();

    for url in prev_map.urls::<Vec<_>>() {
        let prev_cfg = prev_map.get(&url);
        let next_cfg = next_map.get(&url);
        if next_cfg.is_none() || prev_cfg != next_cfg {
            endpoint.remove_relay(&url).await;
        }
    }
    for url in next_map.urls::<Vec<_>>() {
        if let Some(next_cfg) = next_map.get(&url) {
            let prev_cfg = prev_map.get(&url);
            if prev_cfg.as_ref() != Some(&next_cfg) {
                endpoint.insert_relay(url.clone(), next_cfg).await;
            }
        }
    }
    endpoint.network_change().await;
    Ok(())
}

/// Returns the current live connection & authentication status for every home relay on `endpoint`.
pub fn snapshot_relay_statuses(endpoint: &Endpoint) -> Vec<RelayConnectionStatus> {
    endpoint
        .home_relay_status()
        .get()
        .into_iter()
        .map(|s| RelayConnectionStatus {
            url: s.url().to_string(),
            connected: s.is_connected(),
            auth_denied_reason: s.auth_denied_reason().map(ToOwned::to_owned),
            protocol_incompatible: s.is_protocol_incompatible(),
            last_error: s.last_error().map(|e| format!("{e:#}")),
        })
        .collect()
}

/// Builds a WebSocket upgrade `Request` for a signaling relay with any user-configured HTTP headers.
pub fn build_ws_client_request(
    url_str: &str,
    headers: &[HttpHeaderEntry],
) -> SignalingResult<tokio_tungstenite::tungstenite::http::Request<()>> {
    let mut req = url_str
        .trim()
        .into_client_request()
        .map_err(|e| SignalingError::Relay(format!("invalid WebSocket URL '{url_str}': {e}")))?;
    for hdr in headers {
        let name = HeaderName::from_bytes(hdr.name.trim().as_bytes()).map_err(|e| {
            SignalingError::Relay(format!("invalid header name '{}': {e}", hdr.name))
        })?;
        let val = HeaderValue::from_str(hdr.value.trim()).map_err(|e| {
            SignalingError::Relay(format!("invalid header value for '{}': {e}", hdr.name))
        })?;
        req.headers_mut().insert(name, val);
    }
    Ok(req)
}

/// Sends one length-prefixed `WireEnvelope` over a fresh bidirectional QUIC control stream.
pub async fn send_wire_envelope(
    conn: &Connection,
    envelope: &WireEnvelope,
) -> SignalingResult<()> {
    let payload = envelope.encode_to_vec();
    if payload.len() > MAX_WIRE_FRAME_BYTES {
        return Err(SignalingError::Framing(format!(
            "wire envelope too large: {} bytes",
            payload.len()
        )));
    }
    let (mut send, _recv) = conn
        .open_bi()
        .await
        .map_err(|e| SignalingError::Iroh(format!("open_bi failed: {e}")))?;
    let len_prefix = (payload.len() as u32).to_be_bytes();
    send.write_all(&len_prefix)
        .await
        .map_err(|e| SignalingError::Framing(e.to_string()))?;
    send.write_all(&payload)
        .await
        .map_err(|e| SignalingError::Framing(e.to_string()))?;
    send.finish()
        .map_err(|e| SignalingError::Framing(e.to_string()))?;
    Ok(())
}

/// Accepts one bidirectional control stream and reads a length-prefixed `WireEnvelope`.
pub async fn recv_wire_envelope(conn: &Connection) -> SignalingResult<WireEnvelope> {
    let (_send, mut recv) = conn
        .accept_bi()
        .await
        .map_err(|e| SignalingError::Iroh(format!("accept_bi failed: {e}")))?;
    let mut len_buf = [0u8; 4];
    recv.read_exact(&mut len_buf)
        .await
        .map_err(|e| SignalingError::Framing(e.to_string()))?;
    let frame_len = u32::from_be_bytes(len_buf) as usize;
    if frame_len == 0 || frame_len > MAX_WIRE_FRAME_BYTES {
        return Err(SignalingError::Framing(format!(
            "invalid wire frame length: {frame_len}"
        )));
    }
    let mut buf = vec![0u8; frame_len];
    recv.read_exact(&mut buf)
        .await
        .map_err(|e| SignalingError::Framing(e.to_string()))?;
    WireEnvelope::decode(buf.as_slice()).map_err(|e| SignalingError::Protobuf(e.to_string()))
}

/// Dials a remote peer's `/kybercall/ctrl/1` endpoint by `EndpointAddr` (supporting LAN/direct/relay).
pub async fn dial_control_peer(
    endpoint: &Endpoint,
    peer: impl Into<EndpointAddr>,
) -> SignalingResult<Connection> {
    endpoint
        .connect(peer, CONTROL_ALPN)
        .await
        .map_err(|e| SignalingError::Iroh(format!("control dial failed: {e}")))
}

/// Dials a remote peer's `/kybercall/file/1` endpoint for authenticated chunked E2EE file pulls.
pub async fn dial_file_peer(
    endpoint: &Endpoint,
    peer: impl Into<EndpointAddr>,
) -> SignalingResult<Connection> {
    endpoint
        .connect(peer, FILE_TRANSFER_ALPN)
        .await
        .map_err(|e| SignalingError::Iroh(format!("file transfer dial failed: {e}")))
}

/// Converts a 32-byte persisted Ed25519 key into an `iroh::EndpointId`.
pub fn endpoint_id_from_bytes(bytes: &[u8; 32]) -> SignalingResult<EndpointId> {
    EndpointId::from_bytes(bytes)
        .map_err(|e| SignalingError::Iroh(format!("invalid endpoint id bytes: {e}")))
}

/// Result of probing any user-configured relay or signaling server URL from the Android UI.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EndpointProbeResult {
    pub url: String,
    pub reachable: bool,
    pub rtt_ms: Option<u32>,
    pub detail: String,
}

/// Live reachability & latency probe for any user-entered Iroh relay, Nostr relay,
/// custom WebSocket relay, or Pkarr URL (supports custom ports & short timeout).
pub async fn probe_endpoint_url(
    url_str: &str,
    kind: Option<SignalingBackendKind>,
    timeout: Duration,
) -> EndpointProbeResult {
    probe_endpoint_url_with_options(url_str, kind, None, None, &[], None, timeout).await
}

/// Live reachability, key-format, and header-aware probe for Iroh relays & WebSocket endpoints.
pub async fn probe_endpoint_url_with_options(
    url_str: &str,
    kind: Option<SignalingBackendKind>,
    auth_mode: Option<RelayAuthMode>,
    auth_secret: Option<&str>,
    custom_headers: &[HttpHeaderEntry],
    local_endpoint_id: Option<EndpointId>,
    timeout: Duration,
) -> EndpointProbeResult {
    let parsed = match Url::parse(url_str.trim()) {
        Ok(u) => u,
        Err(e) => {
            return EndpointProbeResult {
                url: url_str.to_string(),
                reachable: false,
                rtt_ms: None,
                detail: format!("Invalid URL: {e}"),
            };
        }
    };

    // Validate Iroh Services API key format early so users see instant feedback
    if auth_mode == Some(RelayAuthMode::IrohServicesApiKey) {
        let ep_id = local_endpoint_id.unwrap_or_else(|| SecretKey::from_bytes(&[1u8; 32]).public());
        let secret = auth_secret.unwrap_or("");
        if let Err(e) = mint_iroh_services_relay_token(secret, ep_id) {
            return EndpointProbeResult {
                url: url_str.to_string(),
                reachable: false,
                rtt_ms: None,
                detail: e.to_string(),
            };
        }
    } else if auth_mode == Some(RelayAuthMode::BearerToken)
        && auth_secret.map(str::trim).unwrap_or("").is_empty()
    {
        return EndpointProbeResult {
            url: url_str.to_string(),
            reachable: false,
            rtt_ms: None,
            detail: "Bearer token is empty".into(),
        };
    }

    let Some(host) = parsed.host_str() else {
        return EndpointProbeResult {
            url: url_str.to_string(),
            reachable: false,
            rtt_ms: None,
            detail: "URL is missing a host".into(),
        };
    };
    let port = parsed.port_or_known_default().unwrap_or(443);
    let addr = format!("{host}:{port}");
    let start = Instant::now();

    if matches!(
        kind,
        Some(SignalingBackendKind::NostrRelay | SignalingBackendKind::CustomWebSocketRelay)
    ) && (parsed.scheme() == "ws" || parsed.scheme() == "wss")
    {
        install_rustls_ring_provider();
        let req = match build_ws_client_request(url_str, custom_headers) {
            Ok(r) => r,
            Err(e) => {
                return EndpointProbeResult {
                    url: url_str.to_string(),
                    reachable: false,
                    rtt_ms: None,
                    detail: e.to_string(),
                };
            }
        };
        match tokio::time::timeout(timeout, tokio_tungstenite::connect_async(req)).await {
            Ok(Ok((mut ws, _resp))) => {
                let rtt = start.elapsed().as_millis() as u32;
                let _ = ws.close(None).await;
                return EndpointProbeResult {
                    url: url_str.to_string(),
                    reachable: true,
                    rtt_ms: Some(rtt),
                    detail: "WebSocket handshake OK".into(),
                };
            }
            Ok(Err(e)) => {
                return EndpointProbeResult {
                    url: url_str.to_string(),
                    reachable: false,
                    rtt_ms: None,
                    detail: format!("WebSocket error: {e}"),
                };
            }
            Err(_) => {
                return EndpointProbeResult {
                    url: url_str.to_string(),
                    reachable: false,
                    rtt_ms: None,
                    detail: format!("Timed out after {}ms", timeout.as_millis()),
                };
            }
        }
    }

    match tokio::time::timeout(timeout, TcpStream::connect(&addr)).await {
        Ok(Ok(_stream)) => {
            let suffix = match auth_mode {
                Some(RelayAuthMode::IrohServicesApiKey) => " · Iroh API key valid",
                Some(RelayAuthMode::BearerToken) => " · Bearer token configured",
                _ => "",
            };
            EndpointProbeResult {
                url: url_str.to_string(),
                reachable: true,
                rtt_ms: Some(start.elapsed().as_millis() as u32),
                detail: format!("TCP connect to {addr} OK{suffix}"),
            }
        }
        Ok(Err(e)) => EndpointProbeResult {
            url: url_str.to_string(),
            reachable: false,
            rtt_ms: None,
            detail: format!("Connection failed: {e}"),
        },
        Err(_) => EndpointProbeResult {
            url: url_str.to_string(),
            reachable: false,
            rtt_ms: None,
            detail: format!("Timed out after {}ms", timeout.as_millis()),
        },
    }
}
