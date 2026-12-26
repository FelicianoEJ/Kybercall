use thiserror::Error;

#[derive(Debug, Error)]
pub enum CoreError {
    #[error("Crypto error: {0}")]
    Crypto(#[from] scytale_crypto::CryptoError),

    #[error("Storage error: {0}")]
    Storage(#[from] scytale_storage::StorageError),

    #[error("Signaling error: {0}")]
    Signaling(#[from] scytale_signaling::SignalingError),

    #[error("Media error: {0}")]
    Media(#[from] scytale_media::MediaError),

    #[error("Signal protocol error: {0}")]
    Signal(#[from] libsignal_protocol::SignalProtocolError),

    #[error("Invalid call state transition: {0}")]
    InvalidState(String),

    #[error("Contact not found: {0}")]
    ContactNotFound(String),

    #[error("Untrusted identity key for peer {peer_id} — re-verify Safety Number before calling")]
    UntrustedIdentity { peer_id: String },

    #[error("Channel binding mismatch for call {0}")]
    ChannelBindingFailed(String),

    #[error("Engine not initialized: {0}")]
    NotInitialized(String),
}

pub type CoreResult<T> = Result<T, CoreError>;
