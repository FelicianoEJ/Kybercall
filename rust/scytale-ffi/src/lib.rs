//! UniFFI bindings (Kotlin / future Swift) for the cross-platform Scytale Rust core.
//!
//! Exposes zero-account cryptographic identity, Signal PQXDH + Safety Numbers,
//! runtime-extensible `NetworkProfile` management, CVE-2026-113380 hardened immediate
//! call teardown, and SFrame-encrypted `moq-lite-07` audio/video frame I/O.

use std::sync::{Arc, Once};

use scytale_core::{
    CallNetworkMetrics, CallPhase, CallStateSnapshot, CoreError, CoreEventSink, IncomingCallOffer,
    ScytaleCore,
};
use scytale_crypto::MediaTrackKind;
use scytale_media::DecryptedMediaFrame;
use scytale_signaling::EndpointProbeResult;
use scytale_storage::{
    CallLogRecord, ContactRecord, DiscoveryConfig, IrohRelayPolicy, NetworkProfile, RelayServer,
    SignalingBackendKind, SignalingEndpoint, TrustState,
};
use tokio::runtime::Runtime;
use zeroize::Zeroize;

uniffi::setup_scaffolding!();

static INIT_LOGGING: Once = Once::new();

fn init_platform_logging() {
    INIT_LOGGING.call_once(|| {
        #[cfg(target_os = "android")]
        {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_max_level(log::LevelFilter::Info)
                    .with_tag("ScytaleCore"),
            );
        }
    });
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum ScytaleFfiError {
    #[error("cryptography error: {reason}")]
    Crypto { reason: String },
    #[error("storage error: {reason}")]
    Storage { reason: String },
    #[error("signaling error: {reason}")]
    Signaling { reason: String },
    #[error("media error: {reason}")]
    Media { reason: String },
    #[error("untrusted identity for peer {peer_id}; verify safety numbers")]
    UntrustedIdentity { peer_id: String },
    #[error("contact not found: {peer_id}")]
    ContactNotFound { peer_id: String },
    #[error("invalid state: {reason}")]
    InvalidState { reason: String },
    #[error("internal error: {reason}")]
    Internal { reason: String },
}

impl From<CoreError> for ScytaleFfiError {
    fn from(err: CoreError) -> Self {
        match err {
            CoreError::Crypto(e) => Self::Crypto {
                reason: e.to_string(),
            },
            CoreError::Signal(e) => Self::Crypto {
                reason: e.to_string(),
            },
            CoreError::Storage(e) => Self::Storage {
                reason: e.to_string(),
            },
            CoreError::Signaling(e) => Self::Signaling {
                reason: e.to_string(),
            },
            CoreError::Media(e) => Self::Media {
                reason: e.to_string(),
            },
            CoreError::UntrustedIdentity { peer_id } => Self::UntrustedIdentity { peer_id },
            CoreError::ContactNotFound(peer_id) => Self::ContactNotFound { peer_id },
            CoreError::InvalidState(reason) => Self::InvalidState { reason },
            CoreError::NotInitialized(what) => Self::InvalidState {
                reason: format!("not initialized: {what}"),
            },
            CoreError::ChannelBindingFailed(call_id) => Self::Crypto {
                reason: format!("QUIC-Signal channel binding verification failed for {call_id}"),
            },
        }
    }
}

#[derive(Copy, Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum FfiTrustState {
    Unverified,
    Verified,
    IdentityChanged,
}

impl From<TrustState> for FfiTrustState {
    fn from(v: TrustState) -> Self {
        match v {
            TrustState::Unverified => Self::Unverified,
            TrustState::Verified => Self::Verified,
            TrustState::IdentityChanged => Self::IdentityChanged,
        }
    }
}

#[derive(Copy, Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum FfiCallPhase {
    Idle,
    Dialing,
    Ringing,
    ConnectingMedia,
    Active,
    Ending,
}

impl From<CallPhase> for FfiCallPhase {
    fn from(v: CallPhase) -> Self {
        match v {
            CallPhase::Idle => Self::Idle,
            CallPhase::Dialing => Self::Dialing,
            CallPhase::Ringing => Self::Ringing,
            CallPhase::ConnectingMedia => Self::ConnectingMedia,
            CallPhase::Active => Self::Active,
            CallPhase::Ending => Self::Ending,
        }
    }
}

#[derive(Copy, Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum FfiMediaTrackKind {
    Audio,
    Video,
}

impl From<MediaTrackKind> for FfiMediaTrackKind {
    fn from(v: MediaTrackKind) -> Self {
        match v {
            MediaTrackKind::Audio => Self::Audio,
            MediaTrackKind::Video => Self::Video,
        }
    }
}

#[derive(Copy, Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum FfiSignalingBackendKind {
    NostrRelay,
    CustomWebSocketRelay,
    DirectPeerOnly,
}

impl From<SignalingBackendKind> for FfiSignalingBackendKind {
    fn from(v: SignalingBackendKind) -> Self {
        match v {
            SignalingBackendKind::NostrRelay => Self::NostrRelay,
            SignalingBackendKind::CustomWebSocketRelay => Self::CustomWebSocketRelay,
            SignalingBackendKind::DirectPeerOnly => Self::DirectPeerOnly,
        }
    }
}

impl From<FfiSignalingBackendKind> for SignalingBackendKind {
    fn from(v: FfiSignalingBackendKind) -> Self {
        match v {
            FfiSignalingBackendKind::NostrRelay => Self::NostrRelay,
            FfiSignalingBackendKind::CustomWebSocketRelay => Self::CustomWebSocketRelay,
            FfiSignalingBackendKind::DirectPeerOnly => Self::DirectPeerOnly,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiRelayServer {
    pub url: String,
    pub name: String,
    pub enabled: bool,
}

impl From<RelayServer> for FfiRelayServer {
    fn from(v: RelayServer) -> Self {
        Self {
            url: v.url,
            name: v.name,
            enabled: v.enabled,
        }
    }
}

impl From<FfiRelayServer> for RelayServer {
    fn from(v: FfiRelayServer) -> Self {
        Self {
            url: v.url,
            name: v.name,
            enabled: v.enabled,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum FfiIrohRelayPolicy {
    Disabled,
    CustomOnly { relays: Vec<FfiRelayServer> },
    DefaultPlusCustom { relays: Vec<FfiRelayServer> },
}

impl From<IrohRelayPolicy> for FfiIrohRelayPolicy {
    fn from(v: IrohRelayPolicy) -> Self {
        match v {
            IrohRelayPolicy::Disabled => Self::Disabled,
            IrohRelayPolicy::CustomOnly { relays } => Self::CustomOnly {
                relays: relays.into_iter().map(Into::into).collect(),
            },
            IrohRelayPolicy::DefaultPlusCustom { relays } => Self::DefaultPlusCustom {
                relays: relays.into_iter().map(Into::into).collect(),
            },
        }
    }
}

impl From<FfiIrohRelayPolicy> for IrohRelayPolicy {
    fn from(v: FfiIrohRelayPolicy) -> Self {
        match v {
            FfiIrohRelayPolicy::Disabled => Self::Disabled,
            FfiIrohRelayPolicy::CustomOnly { relays } => Self::CustomOnly {
                relays: relays.into_iter().map(Into::into).collect(),
            },
            FfiIrohRelayPolicy::DefaultPlusCustom { relays } => Self::DefaultPlusCustom {
                relays: relays.into_iter().map(Into::into).collect(),
            },
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiDiscoveryConfig {
    pub enable_mdns: bool,
    pub custom_pkarr_url: Option<String>,
    pub enable_public_dns_lookup: bool,
}

impl From<DiscoveryConfig> for FfiDiscoveryConfig {
    fn from(v: DiscoveryConfig) -> Self {
        Self {
            enable_mdns: v.enable_mdns,
            custom_pkarr_url: v.custom_pkarr_url,
            enable_public_dns_lookup: v.enable_public_dns_lookup,
        }
    }
}

impl From<FfiDiscoveryConfig> for DiscoveryConfig {
    fn from(v: FfiDiscoveryConfig) -> Self {
        Self {
            enable_mdns: v.enable_mdns,
            custom_pkarr_url: v.custom_pkarr_url,
            enable_public_dns_lookup: v.enable_public_dns_lookup,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiSignalingEndpoint {
    pub id: String,
    pub kind: FfiSignalingBackendKind,
    pub url: String,
    pub label: String,
    pub enabled: bool,
}

impl From<SignalingEndpoint> for FfiSignalingEndpoint {
    fn from(v: SignalingEndpoint) -> Self {
        Self {
            id: v.id,
            kind: v.kind.into(),
            url: v.url,
            label: v.label,
            enabled: v.enabled,
        }
    }
}

impl From<FfiSignalingEndpoint> for SignalingEndpoint {
    fn from(v: FfiSignalingEndpoint) -> Self {
        Self {
            id: v.id,
            kind: v.kind.into(),
            url: v.url,
            label: v.label,
            enabled: v.enabled,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiNetworkProfile {
    pub id: String,
    pub name: String,
    pub iroh_relay_policy: FfiIrohRelayPolicy,
    pub discovery: FfiDiscoveryConfig,
    pub signaling_endpoints: Vec<FfiSignalingEndpoint>,
    pub force_relay_only: bool,
    pub socks5_proxy: Option<String>,
}

impl From<NetworkProfile> for FfiNetworkProfile {
    fn from(v: NetworkProfile) -> Self {
        Self {
            id: v.id,
            name: v.name,
            iroh_relay_policy: v.iroh_relay_policy.into(),
            discovery: v.discovery.into(),
            signaling_endpoints: v.signaling_endpoints.into_iter().map(Into::into).collect(),
            force_relay_only: v.force_relay_only,
            socks5_proxy: v.socks5_proxy,
        }
    }
}

impl From<FfiNetworkProfile> for NetworkProfile {
    fn from(v: FfiNetworkProfile) -> Self {
        Self {
            id: v.id,
            name: v.name,
            iroh_relay_policy: v.iroh_relay_policy.into(),
            discovery: v.discovery.into(),
            signaling_endpoints: v.signaling_endpoints.into_iter().map(Into::into).collect(),
            force_relay_only: v.force_relay_only,
            socks5_proxy: v.socks5_proxy,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiNetworkProfileEntry {
    pub profile: FfiNetworkProfile,
    pub is_active: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiEndpointProbeResult {
    pub url: String,
    pub reachable: bool,
    pub rtt_ms: Option<u32>,
    pub detail: String,
}

impl From<EndpointProbeResult> for FfiEndpointProbeResult {
    fn from(v: EndpointProbeResult) -> Self {
        Self {
            url: v.url,
            reachable: v.reachable,
            rtt_ms: v.rtt_ms,
            detail: v.detail,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiLocalIdentity {
    pub display_name: String,
    pub peer_id: String,
    pub endpoint_id_hex: String,
    pub registration_id: u32,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiContactInfo {
    pub peer_id: String,
    pub alias: String,
    pub iroh_endpoint_id_hex: String,
    pub trust_state: FfiTrustState,
    pub relay_hints: Vec<String>,
    pub created_at_ms: i64,
    pub last_verified_at_ms: Option<i64>,
}

impl From<ContactRecord> for FfiContactInfo {
    fn from(c: ContactRecord) -> Self {
        Self {
            peer_id: c.peer_id,
            alias: c.alias,
            iroh_endpoint_id_hex: c.iroh_endpoint_id.iter().map(|b| format!("{b:02x}")).collect(),
            trust_state: c.trust_state.into(),
            relay_hints: c.relay_hints,
            created_at_ms: c.created_at_ms,
            last_verified_at_ms: c.last_verified_at_ms,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiSafetyNumberInfo {
    pub digits: String,
    pub formatted: String,
    pub scannable_bytes: Vec<u8>,
    pub trust_state: FfiTrustState,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiCallLogEntry {
    pub call_id: String,
    pub peer_id: String,
    pub outgoing: bool,
    pub with_video: bool,
    pub started_at_ms: i64,
    pub duration_secs: u64,
    pub outcome: String,
}

impl From<CallLogRecord> for FfiCallLogEntry {
    fn from(r: CallLogRecord) -> Self {
        Self {
            call_id: r.call_id,
            peer_id: r.peer_id,
            outgoing: r.outgoing,
            with_video: r.with_video,
            started_at_ms: r.started_at_ms,
            duration_secs: r.duration_secs,
            outcome: r.outcome,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiCallStateEvent {
    pub call_id: String,
    pub peer_id: String,
    pub peer_alias: String,
    pub phase: FfiCallPhase,
    pub outgoing: bool,
    pub with_video: bool,
    pub audio_muted: bool,
    pub video_enabled: bool,
    pub remote_audio_muted: bool,
    pub remote_video_enabled: bool,
    pub trust_state: FfiTrustState,
    pub end_reason: Option<String>,
}

impl From<CallStateSnapshot> for FfiCallStateEvent {
    fn from(s: CallStateSnapshot) -> Self {
        Self {
            call_id: s.call_id,
            peer_id: s.peer_id,
            peer_alias: s.peer_alias,
            phase: s.phase.into(),
            outgoing: s.outgoing,
            with_video: s.with_video,
            audio_muted: s.audio_muted,
            video_enabled: s.video_enabled,
            remote_audio_muted: s.remote_audio_muted,
            remote_video_enabled: s.remote_video_enabled,
            trust_state: s.trust_state.into(),
            end_reason: s.end_reason,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiIncomingCallInfo {
    pub call_id: String,
    pub peer_id: String,
    pub peer_alias: String,
    pub with_video: bool,
    pub trust_state: FfiTrustState,
}

impl From<IncomingCallOffer> for FfiIncomingCallInfo {
    fn from(o: IncomingCallOffer) -> Self {
        Self {
            call_id: o.call_id,
            peer_id: o.peer_id,
            peer_alias: o.peer_alias,
            with_video: o.with_video,
            trust_state: o.trust_state.into(),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiDecryptedMediaFrame {
    pub call_id: String,
    pub track: FfiMediaTrackKind,
    pub timestamp_ms: u64,
    pub is_keyframe: bool,
    pub payload: Vec<u8>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiCallNetworkMetrics {
    pub call_id: String,
    pub transport_path: String,
    pub sframe_tx_key_id: u64,
    pub audio_tx_frames: u64,
    pub audio_rx_frames: u64,
    pub video_tx_frames: u64,
    pub video_rx_frames: u64,
    pub sframe_decrypt_failures: u64,
}

impl From<CallNetworkMetrics> for FfiCallNetworkMetrics {
    fn from(m: CallNetworkMetrics) -> Self {
        Self {
            call_id: m.call_id,
            transport_path: m.transport_path,
            sframe_tx_key_id: m.sframe_tx_key_id,
            audio_tx_frames: m.media_stats.audio_tx_frames,
            audio_rx_frames: m.media_stats.audio_rx_frames,
            video_tx_frames: m.media_stats.video_tx_frames,
            video_rx_frames: m.media_stats.video_rx_frames,
            sframe_decrypt_failures: m.media_stats.dropped_auth_frames,
        }
    }
}

/// Callback trait implemented in Kotlin (or Swift) to receive real-time events from Rust.
#[uniffi::export(callback_interface)]
pub trait ScytaleEventListener: Send + Sync {
    fn on_call_state_changed(&self, event: FfiCallStateEvent);
    fn on_incoming_call(&self, info: FfiIncomingCallInfo);
    fn on_identity_key_changed(&self, peer_id: String, new_safety_number_formatted: String);
    fn on_decrypted_media_frame(&self, frame: FfiDecryptedMediaFrame);
    fn on_network_metrics(&self, metrics: FfiCallNetworkMetrics);
}

struct ListenerBridge {
    inner: Box<dyn ScytaleEventListener>,
}

impl CoreEventSink for ListenerBridge {
    fn on_call_state_changed(&self, snapshot: CallStateSnapshot) {
        self.inner.on_call_state_changed(snapshot.into());
    }

    fn on_incoming_call(&self, offer: IncomingCallOffer) {
        self.inner.on_incoming_call(offer.into());
    }

    fn on_identity_key_changed(&self, peer_id: String, new_safety_number_formatted: String) {
        self.inner
            .on_identity_key_changed(peer_id, new_safety_number_formatted);
    }

    fn on_decrypted_media_frame(&self, call_id: String, frame: DecryptedMediaFrame) {
        self.inner.on_decrypted_media_frame(FfiDecryptedMediaFrame {
            call_id,
            track: frame.track.into(),
            timestamp_ms: frame.timestamp_ms,
            is_keyframe: frame.is_keyframe,
            payload: frame.payload,
        });
    }

    fn on_network_metrics(&self, metrics: CallNetworkMetrics) {
        self.inner.on_network_metrics(metrics.into());
    }
}

#[uniffi::export]
pub fn scytale_version() -> String {
    scytale_core::core_version().to_string()
}

#[uniffi::export]
pub fn default_zero_server_profile() -> FfiNetworkProfile {
    NetworkProfile::zero_server_lan_default().into()
}

#[uniffi::export]
pub fn validate_network_profile(profile: FfiNetworkProfile) -> Result<(), ScytaleFfiError> {
    let native: NetworkProfile = profile.into();
    native
        .validate()
        .map_err(|e| ScytaleFfiError::Storage {
            reason: e.to_string(),
        })
}

/// Primary cross-platform engine handle exposed to Android/Kotlin via UniFFI.
#[derive(uniffi::Object)]
pub struct ScytaleEngine {
    rt: Arc<Runtime>,
    core: Arc<ScytaleCore>,
}

#[uniffi::export]
impl ScytaleEngine {
    /// Opens the encrypted SQLCipher vault, initializes Signal + Iroh identities on first boot,
    /// and binds the serverless P2P endpoint using the persisted `NetworkProfile`.
    #[uniffi::constructor]
    pub fn open(
        db_path: String,
        mut vault_key: Vec<u8>,
        default_display_name: String,
    ) -> Result<Arc<Self>, ScytaleFfiError> {
        init_platform_logging();
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .thread_name("scytale-rt")
            .enable_all()
            .build()
            .map_err(|e| ScytaleFfiError::Internal {
                reason: format!("failed to start tokio runtime: {e}"),
            })?;

        let core_res = rt.block_on(ScytaleCore::open(
            &db_path,
            &vault_key,
            &default_display_name,
            None,
        ));
        vault_key.zeroize();
        let core = core_res?;

        Ok(Arc::new(Self {
            rt: Arc::new(rt),
            core,
        }))
    }

    pub fn set_event_listener(&self, listener: Box<dyn ScytaleEventListener>) {
        self.core
            .set_event_sink(Arc::new(ListenerBridge { inner: listener }));
    }

    pub fn get_local_identity(&self) -> Result<FfiLocalIdentity, ScytaleFfiError> {
        let dev = self.core.local_device()?;
        let peer_id = self.core.local_peer_id()?;
        Ok(FfiLocalIdentity {
            display_name: dev.display_name,
            peer_id,
            endpoint_id_hex: self.core.local_endpoint_id_hex(),
            registration_id: dev.registration_id,
        })
    }

    pub fn update_display_name(&self, display_name: String) -> Result<(), ScytaleFfiError> {
        self.core.update_display_name(&display_name)?;
        Ok(())
    }

    // ---- Contacts, Pairing & Official Signal Safety Numbers ----

    pub fn export_contact_card(&self, compact: bool) -> Result<String, ScytaleFfiError> {
        Ok(self.core.export_contact_card(compact)?)
    }

    pub fn import_contact_card(
        &self,
        uri: String,
        alias_override: Option<String>,
    ) -> Result<FfiContactInfo, ScytaleFfiError> {
        let rec = self
            .core
            .import_contact_card(&uri, alias_override.as_deref())?;
        Ok(rec.into())
    }

    pub fn list_contacts(&self) -> Result<Vec<FfiContactInfo>, ScytaleFfiError> {
        Ok(self
            .core
            .list_contacts()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_call_history(&self, limit: u32) -> Result<Vec<FfiCallLogEntry>, ScytaleFfiError> {
        Ok(self
            .core
            .list_call_history(limit as usize)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn get_safety_number(&self, peer_id: String) -> Result<FfiSafetyNumberInfo, ScytaleFfiError> {
        let (sn, trust) = self.core.get_safety_number(&peer_id)?;
        Ok(FfiSafetyNumberInfo {
            digits: sn.digits,
            formatted: sn.formatted,
            scannable_bytes: sn.scannable_bytes,
            trust_state: trust.into(),
        })
    }

    pub fn verify_safety_number_qr(
        &self,
        peer_id: String,
        scanned_bytes: Vec<u8>,
    ) -> Result<bool, ScytaleFfiError> {
        Ok(self.core.verify_safety_number_qr(&peer_id, &scanned_bytes)?)
    }

    pub fn mark_contact_verified(
        &self,
        peer_id: String,
        verified: bool,
    ) -> Result<(), ScytaleFfiError> {
        self.core.mark_contact_verified(&peer_id, verified)?;
        Ok(())
    }

    pub fn approve_identity_change(
        &self,
        peer_id: String,
        new_identity_key: Vec<u8>,
    ) -> Result<(), ScytaleFfiError> {
        self.core
            .approve_identity_change(&peer_id, &new_identity_key)?;
        Ok(())
    }

    // ---- Runtime-Extensible Network Profiles & Server Management ----

    pub fn list_network_profiles(&self) -> Result<Vec<FfiNetworkProfileEntry>, ScytaleFfiError> {
        Ok(self
            .core
            .list_network_profiles()?
            .into_iter()
            .map(|(p, is_active)| FfiNetworkProfileEntry {
                profile: p.into(),
                is_active,
            })
            .collect())
    }

    pub fn get_active_network_profile(&self) -> FfiNetworkProfile {
        self.core.get_active_network_profile().into()
    }

    pub async fn save_and_apply_network_profile(
        &self,
        profile: FfiNetworkProfile,
        make_active: bool,
    ) -> Result<(), ScytaleFfiError> {
        let core = Arc::clone(&self.core);
        let native: NetworkProfile = profile.into();
        self.rt
            .spawn(async move {
                core.save_and_apply_network_profile(native, make_active)
                    .await
            })
            .await
            .map_err(|e| ScytaleFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(())
    }

    pub async fn activate_network_profile(
        &self,
        profile_id: String,
    ) -> Result<FfiNetworkProfile, ScytaleFfiError> {
        let core = Arc::clone(&self.core);
        let next = self
            .rt
            .spawn(async move { core.activate_network_profile(&profile_id).await })
            .await
            .map_err(|e| ScytaleFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(next.into())
    }

    pub fn delete_network_profile(&self, profile_id: String) -> Result<(), ScytaleFfiError> {
        self.core.delete_network_profile(&profile_id)?;
        Ok(())
    }

    pub fn import_network_profile_uri(
        &self,
        uri_or_json: String,
    ) -> Result<FfiNetworkProfile, ScytaleFfiError> {
        Ok(self.core.import_network_profile_uri(&uri_or_json)?.into())
    }

    pub fn export_network_profile_uri(
        &self,
        profile_id: String,
    ) -> Result<String, ScytaleFfiError> {
        Ok(self.core.export_network_profile_uri(&profile_id)?)
    }

    pub async fn probe_endpoint(
        &self,
        url: String,
        kind: Option<FfiSignalingBackendKind>,
    ) -> FfiEndpointProbeResult {
        let core = Arc::clone(&self.core);
        let native_kind = kind.map(Into::into);
        match self
            .rt
            .spawn(async move { core.probe_endpoint(&url, native_kind).await })
            .await
        {
            Ok(res) => res.into(),
            Err(e) => FfiEndpointProbeResult {
                url: String::new(),
                reachable: false,
                rtt_ms: None,
                detail: format!("probe task failed: {e}"),
            },
        }
    }

    pub async fn notify_network_changed(&self) {
        let core = Arc::clone(&self.core);
        let _ = self
            .rt
            .spawn(async move { core.notify_network_changed().await })
            .await;
    }

    // ---- 1:1 Encrypted Calling & SFrame Media I/O ----

    pub async fn start_call(
        &self,
        peer_id: String,
        with_video: bool,
    ) -> Result<String, ScytaleFfiError> {
        let core = Arc::clone(&self.core);
        let call_id = self
            .rt
            .spawn(async move { core.start_call(&peer_id, with_video).await })
            .await
            .map_err(|e| ScytaleFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(call_id)
    }

    pub async fn accept_call(
        &self,
        call_id: String,
        with_video: bool,
    ) -> Result<(), ScytaleFfiError> {
        let core = Arc::clone(&self.core);
        self.rt
            .spawn(async move { core.accept_call(&call_id, with_video).await })
            .await
            .map_err(|e| ScytaleFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(())
    }

    pub async fn decline_call(&self, call_id: String) -> Result<(), ScytaleFfiError> {
        let core = Arc::clone(&self.core);
        self.rt
            .spawn(async move { core.decline_call(&call_id).await })
            .await
            .map_err(|e| ScytaleFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(())
    }

    /// Out-of-band lock-free immediate teardown (CVE-2026-113380 mitigation).
    /// Safe to invoke synchronously from Android's Main UI / Telecom disconnect callback.
    pub fn hangup_call_immediate(&self, call_id: String) {
        let _enter = self.rt.enter();
        self.core.hangup_call_immediate(&call_id);
    }

    pub fn is_call_terminated(&self) -> bool {
        self.core.is_call_terminated()
    }

    pub fn set_audio_muted(&self, muted: bool) {
        self.core.set_audio_muted(muted);
    }

    pub fn set_video_enabled(&self, enabled: bool) {
        self.core.set_video_enabled(enabled);
    }

    pub fn send_audio_frame(
        &self,
        opus_bytes: Vec<u8>,
        timestamp_ms: u64,
    ) -> Result<(), ScytaleFfiError> {
        self.core.send_audio_frame(&opus_bytes, timestamp_ms)?;
        Ok(())
    }

    pub fn send_video_frame(
        &self,
        h264_bytes: Vec<u8>,
        timestamp_ms: u64,
        is_keyframe: bool,
    ) -> Result<(), ScytaleFfiError> {
        self.core
            .send_video_frame(&h264_bytes, timestamp_ms, is_keyframe)?;
        Ok(())
    }

    pub async fn rotate_media_keys(&self) -> Result<u64, ScytaleFfiError> {
        let core = Arc::clone(&self.core);
        let new_id = self
            .rt
            .spawn(async move { core.rotate_media_keys().await })
            .await
            .map_err(|e| ScytaleFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(new_id)
    }

    pub fn current_metrics(&self) -> Option<FfiCallNetworkMetrics> {
        self.core.current_metrics().map(Into::into)
    }

    pub async fn shutdown(&self) {
        let core = Arc::clone(&self.core);
        let _ = self.rt.spawn(async move { core.shutdown().await }).await;
    }
}
