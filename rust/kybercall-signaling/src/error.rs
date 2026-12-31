use thiserror::Error;

#[derive(Debug, Error)]
pub enum SignalingError {
    #[error("Invalid contact card URI or payload: {0}")]
    InvalidContactCard(String),

    #[error("Protobuf encode/decode error: {0}")]
    Protobuf(String),

    #[error("Iroh transport error: {0}")]
    Iroh(String),

    #[error("Wire framing error: {0}")]
    Framing(String),

    #[error("Signaling relay error: {0}")]
    Relay(String),

    #[error("Crypto error: {0}")]
    Crypto(#[from] kybercall_crypto::CryptoError),

    #[error("Storage error: {0}")]
    Storage(#[from] kybercall_storage::StorageError),
}

pub type SignalingResult<T> = Result<T, SignalingError>;
