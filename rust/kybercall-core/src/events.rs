use kybercall_media::{DecryptedMediaFrame, MediaStatsSnapshot};
use kybercall_storage::{
    ChatDeliveryState, ChatMessageRecord, GroupChatRecord, GroupMessageRecord, TrustState,
};

/// Configurable Rust diagnostic log severity level.
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum LogLevel {
    Off = 0,
    Error = 1,
    Warn = 2,
    Info = 3,
    Debug = 4,
    Trace = 5,
}

/// Structured Rust log entry emitted to the host developer log store.
#[derive(Clone, Debug)]
pub struct LogRecord {
    pub timestamp_ms: i64,
    pub level: LogLevel,
    pub target: String,
    pub message: String,
}

/// Strict 1:1 call finite-state machine states.
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum CallPhase {
    Idle,
    Dialing,
    Ringing,
    ConnectingMedia,
    Active,
    Ending,
}

/// Snapshot emitted on every call state change.
#[derive(Clone, Debug)]
pub struct CallStateSnapshot {
    pub call_id: String,
    pub peer_id: String,
    pub peer_alias: String,
    pub phase: CallPhase,
    pub outgoing: bool,
    pub with_video: bool,
    pub audio_muted: bool,
    pub video_enabled: bool,
    pub remote_audio_muted: bool,
    pub remote_video_enabled: bool,
    pub trust_state: TrustState,
    pub end_reason: Option<String>,
}

/// Information about a decrypted, Signal-authenticated incoming call.
#[derive(Clone, Debug)]
pub struct IncomingCallOffer {
    pub call_id: String,
    pub peer_id: String,
    pub peer_alias: String,
    pub with_video: bool,
    pub trust_state: TrustState,
}

/// Live network & E2EE telemetry shown in the active call security inspector.
#[derive(Clone, Debug, Default)]
pub struct CallNetworkMetrics {
    pub call_id: String,
    pub transport_path: String,
    pub sframe_tx_key_id: u64,
    pub media_stats: MediaStatsSnapshot,
}

/// Live progress event for chunked E2EE file transfers over `/kybercall/file/1`.
#[derive(Clone, Debug)]
pub struct FileTransferProgressEvent {
    pub transfer_id: String,
    pub message_id: String,
    pub peer_id: String,
    pub group_id: Option<String>,
    pub bytes_done: u64,
    pub total_bytes: u64,
    pub status: String,
    pub error: Option<String>,
}

/// Host callback sink implemented by Kotlin (via UniFFI), Swift, or Rust tests.
pub trait CoreEventSink: Send + Sync {
    fn on_call_state_changed(&self, snapshot: CallStateSnapshot);
    fn on_incoming_call(&self, offer: IncomingCallOffer);
    fn on_identity_key_changed(&self, peer_id: String, new_safety_number_formatted: String);
    fn on_decrypted_media_frame(&self, call_id: String, frame: DecryptedMediaFrame);
    fn on_network_metrics(&self, metrics: CallNetworkMetrics);
    fn on_chat_message_received(&self, _message: ChatMessageRecord) {}
    fn on_chat_delivery_updated(
        &self,
        _peer_id: String,
        _message_id: String,
        _state: ChatDeliveryState,
    ) {
    }
    fn on_group_updated(&self, _group: GroupChatRecord) {}
    fn on_group_message_received(&self, _message: GroupMessageRecord) {}
    fn on_group_delivery_updated(
        &self,
        _group_id: String,
        _message_id: String,
        _state: ChatDeliveryState,
    ) {
    }
    fn on_file_transfer_progress(&self, _event: FileTransferProgressEvent) {}
    fn on_peer_media_preference_changed(&self, _peer_id: String, _preferred_photo_quality: u32) {}
    fn on_log_record(&self, _record: LogRecord) {}
}

/// Default no-op sink when no UI listener is attached yet.
pub struct NoopEventSink;

impl CoreEventSink for NoopEventSink {
    fn on_call_state_changed(&self, _snapshot: CallStateSnapshot) {}
    fn on_incoming_call(&self, _offer: IncomingCallOffer) {}
    fn on_identity_key_changed(&self, _peer_id: String, _new_safety_number_formatted: String) {}
    fn on_decrypted_media_frame(&self, _call_id: String, _frame: DecryptedMediaFrame) {}
    fn on_network_metrics(&self, _metrics: CallNetworkMetrics) {}
}
