use std::str::FromStr;
use std::sync::Once;
use std::time::{Duration, Instant};

use iroh::address_lookup::{DnsAddressLookup, PkarrPublisher};
use iroh::endpoint::{Connection, presets};
use iroh::{Endpoint, EndpointAddr, EndpointId, RelayConfig, RelayMode, RelayUrl, SecretKey};
use iroh_mdns_sd::MdnsAddressLookup;
use prost::Message;
use scytale_storage::{IrohRelayPolicy, NetworkProfile, SignalingBackendKind};
use tokio::net::TcpStream;
use url::Url;

use crate::CONTROL_ALPN;
use crate::error::{SignalingError, SignalingResult};
use crate::proto::WireEnvelope;

/// Maximum wire envelope frame size on `/scytale/ctrl/1` (256 KiB).
pub const MAX_WIRE_FRAME_BYTES: usize = 256 * 1024;

static RUSTLS_INIT: Once = Once::new();

/// Installs the `ring` rustls crypto provider once per process (works identically on Linux and Android NDK).
#[allow(deprecated)]
pub fn install_rustls_ring_provider() {
    RUSTLS_INIT.call_once(|| {
        let _ = rustls::crypto::ring::default_provider().install_default();
    });
}

/// Converts a runtime `IrohRelayPolicy` into an `iroh::RelayMode`.
pub fn relay_mode_from_policy(policy: &IrohRelayPolicy) -> SignalingResult<RelayMode> {
    match policy {
        IrohRelayPolicy::Disabled => Ok(RelayMode::Disabled),
        IrohRelayPolicy::CustomOnly { relays } => {
            let mut urls = Vec::new();
            for relay in relays.iter().filter(|r| r.enabled) {
                let parsed = RelayUrl::from_str(&relay.url).map_err(|e| {
                    SignalingError::Iroh(format!("invalid relay url '{}': {e}", relay.url))
                })?;
                urls.push(parsed);
            }
            if urls.is_empty() {
                Ok(RelayMode::Disabled)
            } else {
                Ok(RelayMode::custom(urls))
            }
        }
        IrohRelayPolicy::DefaultPlusCustom { relays } => {
            let map = RelayMode::Default.relay_map();
            for relay in relays.iter().filter(|r| r.enabled) {
                let parsed = RelayUrl::from_str(&relay.url).map_err(|e| {
                    SignalingError::Iroh(format!("invalid relay url '{}': {e}", relay.url))
                })?;
                map.insert(parsed.clone(), RelayConfig::from(parsed).into());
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

    let relay_mode = relay_mode_from_policy(&profile.iroh_relay_policy)?;
    let mut builder = Endpoint::builder(presets::Minimal)
        .secret_key(SecretKey::from_bytes(&secret_key_bytes))
        .alpns(alpns)
        .relay_mode(relay_mode);

    if profile.discovery.enable_mdns {
        builder = builder.address_lookup(MdnsAddressLookup::builder().service_name("scytale-v1"));
    }
    if profile.discovery.enable_public_dns_lookup {
        builder = builder.address_lookup(DnsAddressLookup::n0_dns());
    }
    if let Some(pkarr_url) = &profile.discovery.custom_pkarr_url {
        let parsed = Url::parse(pkarr_url)
            .map_err(|e| SignalingError::Iroh(format!("invalid pkarr url: {e}")))?;
        builder = builder.address_lookup(PkarrPublisher::builder(parsed));
    }

    builder
        .bind()
        .await
        .map_err(|e| SignalingError::Iroh(format!("failed to bind iroh endpoint: {e}")))
}

/// Hot-reloads custom Iroh relays onto a running endpoint without recreating the process.
pub async fn hot_reload_iroh_relays(
    endpoint: &Endpoint,
    previous: &IrohRelayPolicy,
    next: &IrohRelayPolicy,
) -> SignalingResult<()> {
    let prev_map = relay_mode_from_policy(previous)?.relay_map();
    let next_map = relay_mode_from_policy(next)?.relay_map();

    for url in prev_map.urls::<Vec<_>>() {
        if next_map.get(&url).is_none() {
            endpoint.remove_relay(&url).await;
        }
    }
    for url in next_map.urls::<Vec<_>>() {
        if let Some(cfg) = next_map.get(&url) {
            endpoint.insert_relay(url.clone(), cfg).await;
        }
    }
    endpoint.network_change().await;
    Ok(())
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

/// Dials a remote peer's `/scytale/ctrl/1` endpoint by `EndpointAddr` (supporting LAN/direct/relay).
pub async fn dial_control_peer(
    endpoint: &Endpoint,
    peer: impl Into<EndpointAddr>,
) -> SignalingResult<Connection> {
    endpoint
        .connect(peer, CONTROL_ALPN)
        .await
        .map_err(|e| SignalingError::Iroh(format!("control dial failed: {e}")))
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
        match tokio::time::timeout(timeout, tokio_tungstenite::connect_async(url_str.trim())).await
        {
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
        Ok(Ok(_stream)) => EndpointProbeResult {
            url: url_str.to_string(),
            reachable: true,
            rtt_ms: Some(start.elapsed().as_millis() as u32),
            detail: format!("TCP connect to {addr} OK"),
        },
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
