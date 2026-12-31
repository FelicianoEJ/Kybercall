use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Instant;

use iroh::endpoint::Connection;
use kybercall_crypto::CallMediaSecret;
use kybercall_media::EncryptedMoqSession;
use kybercall_storage::TrustState;

use crate::events::{CallPhase, CallStateSnapshot};

/// In-flight state for the single active 1:1 call.
pub struct ActiveCallContext {
    pub call_id: String,
    pub peer_id: String,
    pub peer_alias: String,
    pub peer_identity_key: Vec<u8>,
    pub peer_endpoint_id: [u8; 32],
    pub outgoing: bool,
    pub with_video: bool,
    pub phase: CallPhase,
    pub audio_muted: bool,
    pub video_enabled: bool,
    pub remote_audio_muted: bool,
    pub remote_video_enabled: bool,
    pub trust_state: TrustState,
    pub tx_key_id: u64,
    pub tx_secret: CallMediaSecret,
    pub rx_key_id: u64,
    pub rx_secret: Option<CallMediaSecret>,
    pub offer_nonce: [u8; 32],
    pub moq_auth_token: Vec<u8>,
    pub control_conn: Option<Connection>,
    pub media_session: Option<Arc<EncryptedMoqSession>>,
    /// Lock-free atomic termination guard shared with SFrame ciphers & MoQ session.
    pub terminated: Arc<AtomicBool>,
    pub started_at: Instant,
    pub started_at_ms: i64,
}

impl ActiveCallContext {
    pub fn snapshot(&self, end_reason: Option<String>) -> CallStateSnapshot {
        CallStateSnapshot {
            call_id: self.call_id.clone(),
            peer_id: self.peer_id.clone(),
            peer_alias: self.peer_alias.clone(),
            phase: self.phase,
            outgoing: self.outgoing,
            with_video: self.with_video,
            audio_muted: self.audio_muted,
            video_enabled: self.video_enabled,
            remote_audio_muted: self.remote_audio_muted,
            remote_video_enabled: self.remote_video_enabled,
            trust_state: self.trust_state,
            end_reason,
        }
    }

    /// Deterministically resolves call glare (both peers dialing simultaneously):
    /// the peer with the lexicographically higher Signal `IdentityKey` stays Caller.
    pub fn local_wins_glare(local_identity_key: &[u8], remote_identity_key: &[u8]) -> bool {
        local_identity_key > remote_identity_key
    }

    /// Out-of-band atomic teardown — never waits on network or FSM queues.
    pub fn force_terminate_local(&self) {
        self.terminated.store(true, Ordering::Release);
        if let Some(media) = &self.media_session {
            media.terminate_immediately();
        }
    }
}
