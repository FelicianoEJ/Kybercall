//! UniFFI bindings (Kotlin / future Swift) for the cross-platform Kybercall Rust core.
//!
//! Exposes zero-account cryptographic identity, Signal PQXDH + Safety Numbers,
//! runtime-extensible `NetworkProfile` management, CVE-2026-113380 hardened immediate
//! call teardown, and SFrame-encrypted `moq-lite-07` audio/video frame I/O.

use std::sync::{Arc, Once};

use kybercall_core::{
    CallNetworkMetrics, CallPhase, CallStateSnapshot, CoreError, CoreEventSink,
    FileTransferProgressEvent, IncomingCallOffer, LogLevel, LogRecord, KybercallCore,
    init_tracing_bridge, set_global_log_level,
};
use kybercall_crypto::MediaTrackKind;
use kybercall_media::DecryptedMediaFrame;
use kybercall_signaling::{EndpointProbeResult, RelayConnectionStatus};
use kybercall_storage::{
    CallLogRecord, ChatAttachmentRecord, ChatDeliveryState, ChatMessageRecord, ChatThreadSummary,
    ContactRecord, DiscoveryConfig, GroupChatRecord, GroupMessageRecord, HttpHeaderEntry,
    IrohRelayPolicy, NetworkProfile, RelayAuthMode, RelayServer, SignalingBackendKind,
    SignalingEndpoint, TrustState,
};
use tokio::runtime::Runtime;
use zeroize::Zeroize;

uniffi::setup_scaffolding!();

static INIT_LOGGING: Once = Once::new();

#[cfg(target_os = "android")]
static INIT_ANDROID_JNI_CONTEXT: Once = Once::new();

/// Registers the Android `JavaVM` and permanent `ApplicationContext` global reference with
/// `iroh::dns::install_android_jni_context` so Iroh's `n0-dns-resolver` can query Android's
/// active Wi-Fi and cellular (`ConnectivityManager` / DNS64) system DNS servers.
#[cfg(target_os = "android")]
#[unsafe(no_mangle)]
pub extern "system" fn Java_net_felicianoej_kybercall_bridge_KybercallAndroidJni_nativeInitContext<'local>(
    mut unowned_env: jni::EnvUnowned<'local>,
    _class: jni::objects::JClass<'local>,
    app_context: jni::objects::JObject<'local>,
) {
    let outcome = unowned_env.with_env(|env| -> jni::errors::Result<()> {
        INIT_ANDROID_JNI_CONTEXT.call_once(|| {
            if let (Ok(vm), Ok(global_ctx)) = (env.get_java_vm(), env.new_global_ref(&app_context))
            {
                let vm_ptr = vm.get_raw().cast::<std::ffi::c_void>();
                let ctx_ptr = global_ctx.into_raw().cast::<std::ffi::c_void>();
                unsafe {
                    kybercall_signaling::install_android_jni_context(vm_ptr, ctx_ptr);
                }
            }
        });
        Ok(())
    });
    let _ = outcome.into_outcome();
}

fn init_platform_logging() {
    INIT_LOGGING.call_once(|| {
        init_tracing_bridge();
        #[cfg(target_os = "android")]
        {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_max_level(log::LevelFilter::Info)
                    .with_tag("KybercallCore"),
            );
        }
    });
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum KybercallFfiError {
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

impl From<CoreError> for KybercallFfiError {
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

#[derive(Copy, Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum FfiRelayAuthMode {
    None,
    IrohServicesApiKey,
    BearerToken,
}

impl From<RelayAuthMode> for FfiRelayAuthMode {
    fn from(v: RelayAuthMode) -> Self {
        match v {
            RelayAuthMode::None => Self::None,
            RelayAuthMode::IrohServicesApiKey => Self::IrohServicesApiKey,
            RelayAuthMode::BearerToken => Self::BearerToken,
        }
    }
}

impl From<FfiRelayAuthMode> for RelayAuthMode {
    fn from(v: FfiRelayAuthMode) -> Self {
        match v {
            FfiRelayAuthMode::None => Self::None,
            FfiRelayAuthMode::IrohServicesApiKey => Self::IrohServicesApiKey,
            FfiRelayAuthMode::BearerToken => Self::BearerToken,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiRelayServer {
    pub url: String,
    pub name: String,
    pub enabled: bool,
    pub auth_mode: FfiRelayAuthMode,
    pub auth_secret: Option<String>,
    pub quic_port: Option<u16>,
}

impl From<RelayServer> for FfiRelayServer {
    fn from(v: RelayServer) -> Self {
        Self {
            url: v.url,
            name: v.name,
            enabled: v.enabled,
            auth_mode: v.auth_mode.into(),
            auth_secret: v.auth_secret,
            quic_port: v.quic_port,
        }
    }
}

impl From<FfiRelayServer> for RelayServer {
    fn from(v: FfiRelayServer) -> Self {
        Self {
            url: v.url,
            name: v.name,
            enabled: v.enabled,
            auth_mode: v.auth_mode.into(),
            auth_secret: v.auth_secret,
            quic_port: v.quic_port,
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
pub struct FfiHttpHeaderEntry {
    pub name: String,
    pub value: String,
}

impl From<HttpHeaderEntry> for FfiHttpHeaderEntry {
    fn from(v: HttpHeaderEntry) -> Self {
        Self {
            name: v.name,
            value: v.value,
        }
    }
}

impl From<FfiHttpHeaderEntry> for HttpHeaderEntry {
    fn from(v: FfiHttpHeaderEntry) -> Self {
        Self {
            name: v.name,
            value: v.value,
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
    pub custom_headers: Vec<FfiHttpHeaderEntry>,
}

impl From<SignalingEndpoint> for FfiSignalingEndpoint {
    fn from(v: SignalingEndpoint) -> Self {
        Self {
            id: v.id,
            kind: v.kind.into(),
            url: v.url,
            label: v.label,
            enabled: v.enabled,
            custom_headers: v.custom_headers.into_iter().map(Into::into).collect(),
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
            custom_headers: v.custom_headers.into_iter().map(Into::into).collect(),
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
pub struct FfiRelayStatus {
    pub url: String,
    pub connected: bool,
    pub auth_denied_reason: Option<String>,
    pub protocol_incompatible: bool,
    pub last_error: Option<String>,
}

impl From<RelayConnectionStatus> for FfiRelayStatus {
    fn from(v: RelayConnectionStatus) -> Self {
        Self {
            url: v.url,
            connected: v.connected,
            auth_denied_reason: v.auth_denied_reason,
            protocol_incompatible: v.protocol_incompatible,
            last_error: v.last_error,
        }
    }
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
    pub preferred_photo_quality: u32,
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
            preferred_photo_quality: c.preferred_photo_quality,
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

#[derive(Copy, Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum FfiLogLevel {
    Off,
    Error,
    Warn,
    Info,
    Debug,
    Trace,
}

impl From<LogLevel> for FfiLogLevel {
    fn from(v: LogLevel) -> Self {
        match v {
            LogLevel::Off => Self::Off,
            LogLevel::Error => Self::Error,
            LogLevel::Warn => Self::Warn,
            LogLevel::Info => Self::Info,
            LogLevel::Debug => Self::Debug,
            LogLevel::Trace => Self::Trace,
        }
    }
}

impl From<FfiLogLevel> for LogLevel {
    fn from(v: FfiLogLevel) -> Self {
        match v {
            FfiLogLevel::Off => Self::Off,
            FfiLogLevel::Error => Self::Error,
            FfiLogLevel::Warn => Self::Warn,
            FfiLogLevel::Info => Self::Info,
            FfiLogLevel::Debug => Self::Debug,
            FfiLogLevel::Trace => Self::Trace,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiLogRecord {
    pub timestamp_ms: i64,
    pub level: FfiLogLevel,
    pub target: String,
    pub message: String,
}

impl From<LogRecord> for FfiLogRecord {
    fn from(r: LogRecord) -> Self {
        Self {
            timestamp_ms: r.timestamp_ms,
            level: r.level.into(),
            target: r.target,
            message: r.message,
        }
    }
}

#[derive(Copy, Clone, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum FfiChatDeliveryState {
    Sending,
    Sent,
    Delivered,
    Failed,
}

impl From<ChatDeliveryState> for FfiChatDeliveryState {
    fn from(v: ChatDeliveryState) -> Self {
        match v {
            ChatDeliveryState::Sending => Self::Sending,
            ChatDeliveryState::Sent => Self::Sent,
            ChatDeliveryState::Delivered => Self::Delivered,
            ChatDeliveryState::Failed => Self::Failed,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiChatMessage {
    pub message_id: String,
    pub peer_id: String,
    pub outgoing: bool,
    pub text_utf8: String,
    pub sent_at_ms: i64,
    pub delivery_state: FfiChatDeliveryState,
    pub read_at_ms: Option<i64>,
    pub attachment_name: Option<String>,
    pub attachment_mime: Option<String>,
    pub attachment_size: Option<u64>,
    pub voice_duration_ms: Option<u32>,
    pub file_transfer_id: Option<String>,
    pub file_transfer_status: Option<String>,
    pub file_preview_jpeg: Option<Vec<u8>>,
}

impl From<ChatMessageRecord> for FfiChatMessage {
    fn from(m: ChatMessageRecord) -> Self {
        Self {
            message_id: m.message_id,
            peer_id: m.peer_id,
            outgoing: m.outgoing,
            text_utf8: m.text_utf8,
            sent_at_ms: m.sent_at_ms,
            delivery_state: m.delivery_state.into(),
            read_at_ms: m.read_at_ms,
            attachment_name: m.attachment_name,
            attachment_mime: m.attachment_mime,
            attachment_size: m.attachment_size,
            voice_duration_ms: m.voice_duration_ms,
            file_transfer_id: m.file_transfer_id,
            file_transfer_status: m.file_transfer_status,
            file_preview_jpeg: m.file_preview_jpeg,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiChatAttachment {
    pub message_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
    pub voice_duration_ms: Option<u32>,
    pub data: Vec<u8>,
}

impl From<ChatAttachmentRecord> for FfiChatAttachment {
    fn from(a: ChatAttachmentRecord) -> Self {
        Self {
            message_id: a.message_id,
            file_name: a.file_name,
            mime_type: a.mime_type,
            size_bytes: a.size_bytes,
            voice_duration_ms: a.voice_duration_ms,
            data: a.data,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiChatThreadSummary {
    pub peer_id: String,
    pub last_message: String,
    pub last_message_at_ms: i64,
    pub unread_count: u32,
}

impl From<ChatThreadSummary> for FfiChatThreadSummary {
    fn from(s: ChatThreadSummary) -> Self {
        Self {
            peer_id: s.peer_id,
            last_message: s.last_message,
            last_message_at_ms: s.last_message_at_ms,
            unread_count: s.unread_count,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiGroupChat {
    pub group_id: String,
    pub name: String,
    pub member_peer_ids: Vec<String>,
    pub created_at_ms: i64,
    pub updated_at_ms: i64,
    pub last_message: String,
    pub last_message_at_ms: i64,
    pub unread_count: u32,
}

impl From<GroupChatRecord> for FfiGroupChat {
    fn from(g: GroupChatRecord) -> Self {
        Self {
            group_id: g.group_id,
            name: g.name,
            member_peer_ids: g.member_peer_ids,
            created_at_ms: g.created_at_ms,
            updated_at_ms: g.updated_at_ms,
            last_message: g.last_message,
            last_message_at_ms: g.last_message_at_ms,
            unread_count: g.unread_count,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiGroupMessage {
    pub message_id: String,
    pub group_id: String,
    pub sender_peer_id: String,
    pub sender_alias: String,
    pub outgoing: bool,
    pub text_utf8: String,
    pub sent_at_ms: i64,
    pub delivery_state: FfiChatDeliveryState,
    pub read_at_ms: Option<i64>,
    pub attachment_name: Option<String>,
    pub attachment_mime: Option<String>,
    pub attachment_size: Option<u64>,
    pub voice_duration_ms: Option<u32>,
    pub file_transfer_id: Option<String>,
    pub file_transfer_status: Option<String>,
    pub file_preview_jpeg: Option<Vec<u8>>,
}

impl From<GroupMessageRecord> for FfiGroupMessage {
    fn from(m: GroupMessageRecord) -> Self {
        Self {
            message_id: m.message_id,
            group_id: m.group_id,
            sender_peer_id: m.sender_peer_id,
            sender_alias: m.sender_alias,
            outgoing: m.outgoing,
            text_utf8: m.text_utf8,
            sent_at_ms: m.sent_at_ms,
            delivery_state: m.delivery_state.into(),
            read_at_ms: m.read_at_ms,
            attachment_name: m.attachment_name,
            attachment_mime: m.attachment_mime,
            attachment_size: m.attachment_size,
            voice_duration_ms: m.voice_duration_ms,
            file_transfer_id: m.file_transfer_id,
            file_transfer_status: m.file_transfer_status,
            file_preview_jpeg: m.file_preview_jpeg,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiFileTransferProgress {
    pub transfer_id: String,
    pub message_id: String,
    pub peer_id: String,
    pub group_id: Option<String>,
    pub bytes_done: u64,
    pub total_bytes: u64,
    pub status: String,
    pub error: Option<String>,
}

impl From<FileTransferProgressEvent> for FfiFileTransferProgress {
    fn from(e: FileTransferProgressEvent) -> Self {
        Self {
            transfer_id: e.transfer_id,
            message_id: e.message_id,
            peer_id: e.peer_id,
            group_id: e.group_id,
            bytes_done: e.bytes_done,
            total_bytes: e.total_bytes,
            status: e.status,
            error: e.error,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct FfiExportedAttachmentMeta {
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
}

/// Callback trait implemented in Kotlin (or Swift) to receive real-time events from Rust.
#[uniffi::export(callback_interface)]
pub trait KybercallEventListener: Send + Sync {
    fn on_call_state_changed(&self, event: FfiCallStateEvent);
    fn on_incoming_call(&self, info: FfiIncomingCallInfo);
    fn on_identity_key_changed(&self, peer_id: String, new_safety_number_formatted: String);
    fn on_decrypted_media_frame(&self, frame: FfiDecryptedMediaFrame);
    fn on_network_metrics(&self, metrics: FfiCallNetworkMetrics);
    fn on_chat_message_received(&self, message: FfiChatMessage);
    fn on_chat_delivery_updated(
        &self,
        peer_id: String,
        message_id: String,
        state: FfiChatDeliveryState,
    );
    fn on_group_updated(&self, group: FfiGroupChat);
    fn on_group_message_received(&self, message: FfiGroupMessage);
    fn on_group_delivery_updated(
        &self,
        group_id: String,
        message_id: String,
        state: FfiChatDeliveryState,
    );
    fn on_file_transfer_progress(&self, progress: FfiFileTransferProgress);
    fn on_peer_media_preference_changed(&self, peer_id: String, preferred_photo_quality: u32);
    fn on_log_record(&self, record: FfiLogRecord);
}

struct ListenerBridge {
    inner: Box<dyn KybercallEventListener>,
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

    fn on_chat_message_received(&self, message: ChatMessageRecord) {
        self.inner.on_chat_message_received(message.into());
    }

    fn on_chat_delivery_updated(
        &self,
        peer_id: String,
        message_id: String,
        state: ChatDeliveryState,
    ) {
        self.inner
            .on_chat_delivery_updated(peer_id, message_id, state.into());
    }

    fn on_group_updated(&self, group: GroupChatRecord) {
        self.inner.on_group_updated(group.into());
    }

    fn on_group_message_received(&self, message: GroupMessageRecord) {
        self.inner.on_group_message_received(message.into());
    }

    fn on_group_delivery_updated(
        &self,
        group_id: String,
        message_id: String,
        state: ChatDeliveryState,
    ) {
        self.inner
            .on_group_delivery_updated(group_id, message_id, state.into());
    }

    fn on_file_transfer_progress(&self, event: FileTransferProgressEvent) {
        self.inner.on_file_transfer_progress(event.into());
    }

    fn on_peer_media_preference_changed(&self, peer_id: String, preferred_photo_quality: u32) {
        self.inner
            .on_peer_media_preference_changed(peer_id, preferred_photo_quality);
    }

    fn on_log_record(&self, record: LogRecord) {
        self.inner.on_log_record(record.into());
    }
}

#[uniffi::export]
pub fn kybercall_version() -> String {
    kybercall_core::core_version().to_string()
}

#[uniffi::export]
pub fn set_rust_log_level(level: FfiLogLevel) {
    set_global_log_level(level.into());
}

#[uniffi::export]
pub fn default_zero_server_profile() -> FfiNetworkProfile {
    NetworkProfile::zero_server_lan_default().into()
}

#[uniffi::export]
pub fn validate_network_profile(profile: FfiNetworkProfile) -> Result<(), KybercallFfiError> {
    let native: NetworkProfile = profile.into();
    native
        .validate()
        .map_err(|e| KybercallFfiError::Storage {
            reason: e.to_string(),
        })
}

/// Primary cross-platform engine handle exposed to Android/Kotlin via UniFFI.
#[derive(uniffi::Object)]
pub struct KybercallEngine {
    rt: Arc<Runtime>,
    core: Arc<KybercallCore>,
}

#[uniffi::export]
impl KybercallEngine {
    /// Opens the encrypted SQLCipher vault, initializes Signal + Iroh identities on first boot,
    /// and binds the serverless P2P endpoint using the persisted `NetworkProfile`.
    #[uniffi::constructor]
    pub fn open(
        db_path: String,
        mut vault_key: Vec<u8>,
        default_display_name: String,
    ) -> Result<Arc<Self>, KybercallFfiError> {
        init_platform_logging();
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .thread_name("kybercall-rt")
            .enable_all()
            .build()
            .map_err(|e| KybercallFfiError::Internal {
                reason: format!("failed to start tokio runtime: {e}"),
            })?;

        let core_res = rt.block_on(KybercallCore::open(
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

    pub fn set_event_listener(&self, listener: Box<dyn KybercallEventListener>) {
        self.core
            .set_event_sink(Arc::new(ListenerBridge { inner: listener }));
    }

    pub fn get_local_identity(&self) -> Result<FfiLocalIdentity, KybercallFfiError> {
        let dev = self.core.local_device()?;
        let peer_id = self.core.local_peer_id()?;
        Ok(FfiLocalIdentity {
            display_name: dev.display_name,
            peer_id,
            endpoint_id_hex: self.core.local_endpoint_id_hex(),
            registration_id: dev.registration_id,
        })
    }

    pub fn update_display_name(&self, display_name: String) -> Result<(), KybercallFfiError> {
        self.core.update_display_name(&display_name)?;
        Ok(())
    }

    // ---- Contacts, Pairing & Official Signal Safety Numbers ----

    pub fn export_contact_card(&self, compact: bool) -> Result<String, KybercallFfiError> {
        Ok(self.core.export_contact_card(compact)?)
    }

    pub fn import_contact_card(
        &self,
        uri: String,
        alias_override: Option<String>,
    ) -> Result<FfiContactInfo, KybercallFfiError> {
        let rec = self
            .core
            .import_contact_card(&uri, alias_override.as_deref())?;
        Ok(rec.into())
    }

    pub fn list_contacts(&self) -> Result<Vec<FfiContactInfo>, KybercallFfiError> {
        Ok(self
            .core
            .list_contacts()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_call_history(&self, limit: u32) -> Result<Vec<FfiCallLogEntry>, KybercallFfiError> {
        Ok(self
            .core
            .list_call_history(limit as usize)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn get_safety_number(&self, peer_id: String) -> Result<FfiSafetyNumberInfo, KybercallFfiError> {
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
    ) -> Result<bool, KybercallFfiError> {
        Ok(self.core.verify_safety_number_qr(&peer_id, &scanned_bytes)?)
    }

    pub fn mark_contact_verified(
        &self,
        peer_id: String,
        verified: bool,
    ) -> Result<(), KybercallFfiError> {
        self.core.mark_contact_verified(&peer_id, verified)?;
        Ok(())
    }

    pub fn approve_identity_change(
        &self,
        peer_id: String,
        new_identity_key: Vec<u8>,
    ) -> Result<(), KybercallFfiError> {
        self.core
            .approve_identity_change(&peer_id, &new_identity_key)?;
        Ok(())
    }

    // ---- Runtime-Extensible Network Profiles & Server Management ----

    pub fn list_network_profiles(&self) -> Result<Vec<FfiNetworkProfileEntry>, KybercallFfiError> {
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

    pub fn list_relay_statuses(&self) -> Vec<FfiRelayStatus> {
        self.core
            .list_relay_statuses()
            .into_iter()
            .map(Into::into)
            .collect()
    }

    pub async fn save_and_apply_network_profile(
        &self,
        profile: FfiNetworkProfile,
        make_active: bool,
    ) -> Result<(), KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let native: NetworkProfile = profile.into();
        self.rt
            .spawn(async move {
                core.save_and_apply_network_profile(native, make_active)
                    .await
            })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(())
    }

    pub async fn activate_network_profile(
        &self,
        profile_id: String,
    ) -> Result<FfiNetworkProfile, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let next = self
            .rt
            .spawn(async move { core.activate_network_profile(&profile_id).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(next.into())
    }

    pub fn delete_network_profile(&self, profile_id: String) -> Result<(), KybercallFfiError> {
        self.core.delete_network_profile(&profile_id)?;
        Ok(())
    }

    pub fn import_network_profile_uri(
        &self,
        uri_or_json: String,
    ) -> Result<FfiNetworkProfile, KybercallFfiError> {
        Ok(self.core.import_network_profile_uri(&uri_or_json)?.into())
    }

    pub fn export_network_profile_uri(
        &self,
        profile_id: String,
    ) -> Result<String, KybercallFfiError> {
        Ok(self.core.export_network_profile_uri(&profile_id)?)
    }

    pub fn export_network_profile_uri_with_options(
        &self,
        profile_id: String,
        include_secrets: bool,
    ) -> Result<String, KybercallFfiError> {
        Ok(self
            .core
            .export_network_profile_uri_with_options(&profile_id, include_secrets)?)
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

    pub async fn probe_endpoint_with_options(
        &self,
        url: String,
        kind: Option<FfiSignalingBackendKind>,
        auth_mode: Option<FfiRelayAuthMode>,
        auth_secret: Option<String>,
        custom_headers: Vec<FfiHttpHeaderEntry>,
    ) -> FfiEndpointProbeResult {
        let core = Arc::clone(&self.core);
        let native_kind = kind.map(Into::into);
        let native_auth = auth_mode.map(Into::into);
        let native_headers: Vec<HttpHeaderEntry> =
            custom_headers.into_iter().map(Into::into).collect();
        match self
            .rt
            .spawn(async move {
                core.probe_endpoint_with_options(
                    &url,
                    native_kind,
                    native_auth,
                    auth_secret.as_deref(),
                    &native_headers,
                )
                .await
            })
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
    ) -> Result<String, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let call_id = self
            .rt
            .spawn(async move { core.start_call(&peer_id, with_video).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(call_id)
    }

    pub async fn accept_call(
        &self,
        call_id: String,
        with_video: bool,
    ) -> Result<(), KybercallFfiError> {
        let core = Arc::clone(&self.core);
        self.rt
            .spawn(async move { core.accept_call(&call_id, with_video).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(())
    }

    pub async fn decline_call(&self, call_id: String) -> Result<(), KybercallFfiError> {
        let core = Arc::clone(&self.core);
        self.rt
            .spawn(async move { core.decline_call(&call_id).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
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
        let _enter = self.rt.enter();
        self.core.set_audio_muted(muted);
    }

    pub fn set_video_enabled(&self, enabled: bool) {
        let _enter = self.rt.enter();
        self.core.set_video_enabled(enabled);
    }

    pub fn send_audio_frame(
        &self,
        opus_bytes: Vec<u8>,
        timestamp_ms: u64,
    ) -> Result<(), KybercallFfiError> {
        self.core.send_audio_frame(&opus_bytes, timestamp_ms)?;
        Ok(())
    }

    pub fn send_video_frame(
        &self,
        h264_bytes: Vec<u8>,
        timestamp_ms: u64,
        is_keyframe: bool,
    ) -> Result<(), KybercallFfiError> {
        self.core
            .send_video_frame(&h264_bytes, timestamp_ms, is_keyframe)?;
        Ok(())
    }

    pub async fn rotate_media_keys(&self) -> Result<u64, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let new_id = self
            .rt
            .spawn(async move { core.rotate_media_keys().await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(new_id)
    }

    pub fn current_metrics(&self) -> Option<FfiCallNetworkMetrics> {
        self.core.current_metrics().map(Into::into)
    }

    pub async fn send_chat_message(
        &self,
        peer_id: String,
        text_utf8: String,
    ) -> Result<FfiChatMessage, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let msg = self
            .rt
            .spawn(async move { core.send_chat_message(&peer_id, &text_utf8).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(msg.into())
    }

    pub async fn send_chat_attachment(
        &self,
        peer_id: String,
        caption_utf8: String,
        file_name: String,
        mime_type: String,
        data: Vec<u8>,
        voice_duration_ms: Option<u32>,
    ) -> Result<FfiChatMessage, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let msg = self
            .rt
            .spawn(async move {
                core.send_chat_attachment(
                    &peer_id,
                    &caption_utf8,
                    &file_name,
                    &mime_type,
                    data,
                    voice_duration_ms,
                )
                .await
            })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(msg.into())
    }

    pub fn get_chat_attachment(
        &self,
        message_id: String,
    ) -> Result<Option<FfiChatAttachment>, KybercallFfiError> {
        Ok(self.core.get_chat_attachment(&message_id)?.map(Into::into))
    }

    pub async fn retry_chat_message(
        &self,
        message_id: String,
    ) -> Result<FfiChatMessage, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let msg = self
            .rt
            .spawn(async move { core.retry_chat_message(&message_id).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(msg.into())
    }

    pub fn list_chat_messages(
        &self,
        peer_id: String,
        limit: u32,
    ) -> Result<Vec<FfiChatMessage>, KybercallFfiError> {
        Ok(self
            .core
            .list_chat_messages(&peer_id, limit as usize)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_chat_summaries(&self) -> Result<Vec<FfiChatThreadSummary>, KybercallFfiError> {
        Ok(self
            .core
            .list_chat_summaries()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn mark_chat_read(&self, peer_id: String) -> Result<(), KybercallFfiError> {
        self.core.mark_chat_read(&peer_id)?;
        Ok(())
    }

    // ---- Serverless E2EE Group Chat & Offline Pending Delivery Queue ----

    pub async fn create_group(
        &self,
        name: String,
        member_peer_ids: Vec<String>,
    ) -> Result<FfiGroupChat, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let group = self
            .rt
            .spawn(async move { core.create_group(&name, member_peer_ids).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(group.into())
    }

    pub async fn rename_group(
        &self,
        group_id: String,
        new_name: String,
    ) -> Result<FfiGroupChat, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let group = self
            .rt
            .spawn(async move { core.rename_group(&group_id, &new_name).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(group.into())
    }

    pub async fn add_group_member(
        &self,
        group_id: String,
        peer_id: String,
    ) -> Result<FfiGroupChat, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let group = self
            .rt
            .spawn(async move { core.add_group_member(&group_id, &peer_id).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(group.into())
    }

    pub async fn leave_group(&self, group_id: String) -> Result<(), KybercallFfiError> {
        let core = Arc::clone(&self.core);
        self.rt
            .spawn(async move { core.leave_group(&group_id).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(())
    }

    pub fn list_groups(&self) -> Result<Vec<FfiGroupChat>, KybercallFfiError> {
        Ok(self
            .core
            .list_groups()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_group_messages(
        &self,
        group_id: String,
        limit: u32,
    ) -> Result<Vec<FfiGroupMessage>, KybercallFfiError> {
        Ok(self
            .core
            .list_group_messages(&group_id, limit as usize)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn get_group_attachment(
        &self,
        message_id: String,
    ) -> Result<Option<FfiChatAttachment>, KybercallFfiError> {
        Ok(self.core.get_group_attachment(&message_id)?.map(Into::into))
    }

    pub fn mark_group_read(&self, group_id: String) -> Result<(), KybercallFfiError> {
        self.core.mark_group_read(&group_id)?;
        Ok(())
    }

    pub async fn send_group_message(
        &self,
        group_id: String,
        text_utf8: String,
    ) -> Result<FfiGroupMessage, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let msg = self
            .rt
            .spawn(async move { core.send_group_message(&group_id, &text_utf8).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(msg.into())
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn send_group_attachment(
        &self,
        group_id: String,
        caption_utf8: String,
        file_name: String,
        mime_type: String,
        data: Vec<u8>,
        voice_duration_ms: Option<u32>,
    ) -> Result<FfiGroupMessage, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let msg = self
            .rt
            .spawn(async move {
                core.send_group_attachment(
                    &group_id,
                    &caption_utf8,
                    &file_name,
                    &mime_type,
                    data,
                    voice_duration_ms,
                )
                .await
            })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(msg.into())
    }

    pub async fn retry_group_message(
        &self,
        message_id: String,
    ) -> Result<FfiGroupMessage, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let msg = self
            .rt
            .spawn(async move { core.retry_group_message(&message_id).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(msg.into())
    }

    pub async fn flush_pending_deliveries(&self) -> u32 {
        let core = Arc::clone(&self.core);
        self.rt
            .spawn(async move { core.flush_all_pending_deliveries().await as u32 })
            .await
            .unwrap_or(0)
    }

    // ---- Chunked E2EE File Transfers (/kybercall/file/1) & Peer Media Quality Hints ----

    #[allow(clippy::too_many_arguments)]
    pub async fn send_chat_file_from_path(
        &self,
        peer_id: String,
        caption_utf8: String,
        file_name: String,
        mime_type: String,
        source_path: String,
        voice_duration_ms: Option<u32>,
        preview_jpeg: Option<Vec<u8>>,
        force_chunked: bool,
    ) -> Result<FfiChatMessage, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let msg = self
            .rt
            .spawn(async move {
                core.send_chat_file_from_path(
                    &peer_id,
                    &caption_utf8,
                    &file_name,
                    &mime_type,
                    std::path::Path::new(&source_path),
                    voice_duration_ms,
                    preview_jpeg,
                    force_chunked,
                )
                .await
            })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(msg.into())
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn send_group_file_from_path(
        &self,
        group_id: String,
        caption_utf8: String,
        file_name: String,
        mime_type: String,
        source_path: String,
        voice_duration_ms: Option<u32>,
        preview_jpeg: Option<Vec<u8>>,
        force_chunked: bool,
    ) -> Result<FfiGroupMessage, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let msg = self
            .rt
            .spawn(async move {
                core.send_group_file_from_path(
                    &group_id,
                    &caption_utf8,
                    &file_name,
                    &mime_type,
                    std::path::Path::new(&source_path),
                    voice_duration_ms,
                    preview_jpeg,
                    force_chunked,
                )
                .await
            })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(msg.into())
    }

    pub async fn download_file_transfer(
        &self,
        transfer_id: String,
    ) -> Result<String, KybercallFfiError> {
        let core = Arc::clone(&self.core);
        let ft = self
            .rt
            .spawn(async move { core.download_file_transfer(&transfer_id).await })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(ft.status.as_str().to_string())
    }

    pub fn decrypt_message_attachment_to_file(
        &self,
        message_id: String,
        is_group: bool,
        dest_path: String,
    ) -> Result<FfiExportedAttachmentMeta, KybercallFfiError> {
        let (file_name, mime_type, size_bytes) = self.core.decrypt_message_attachment_to_file(
            &message_id,
            is_group,
            std::path::Path::new(&dest_path),
        )?;
        Ok(FfiExportedAttachmentMeta {
            file_name,
            mime_type,
            size_bytes,
        })
    }

    pub async fn set_local_media_preference(
        &self,
        preferred_photo_quality: u32,
        preferred_max_inline_mb: u32,
        broadcast_to_contacts: bool,
    ) -> Result<(), KybercallFfiError> {
        let core = Arc::clone(&self.core);
        self.rt
            .spawn(async move {
                core.set_local_media_preference(
                    preferred_photo_quality,
                    preferred_max_inline_mb,
                    broadcast_to_contacts,
                )
                .await
            })
            .await
            .map_err(|e| KybercallFfiError::Internal {
                reason: e.to_string(),
            })??;
        Ok(())
    }

    pub async fn shutdown(&self) {
        let core = Arc::clone(&self.core);
        let _ = self.rt.spawn(async move { core.shutdown().await }).await;
    }
}
