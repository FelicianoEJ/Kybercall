use thiserror::Error;

#[derive(Debug, Error)]
pub enum CryptoError {
    #[error("Signal protocol error: {0}")]
    Signal(#[from] libsignal_protocol::SignalProtocolError),

    #[error("Signal safety number fingerprint error: {0}")]
    Fingerprint(String),

    #[error("Invalid cryptographic key or device ID: {0}")]
    InvalidKeyFormat(String),

    #[error("SFrame media encryption/decryption error: {0}")]
    SFrame(String),

    #[error("Invalid key length: expected {expected} bytes, got {actual}")]
    InvalidKeyLength { expected: usize, actual: usize },

    #[error("Channel binding verification failed")]
    ChannelBindingMismatch,

    #[error("Media cipher is terminated")]
    Terminated,

    #[error("Key derivation error: {0}")]
    KeyDerivation(String),
}

pub type CryptoResult<T> = Result<T, CryptoError>;
