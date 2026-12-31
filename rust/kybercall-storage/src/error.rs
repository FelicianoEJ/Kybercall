use thiserror::Error;

#[derive(Debug, Error)]
pub enum StorageError {
    #[error("SQLCipher database error: {0}")]
    Sql(#[from] rusqlite::Error),

    #[error("Invalid vault key: expected 32 bytes, got {0}")]
    InvalidVaultKeyLength(usize),

    #[error("Failed to unlock SQLCipher vault (wrong key or corrupted database)")]
    VaultUnlockFailed,

    #[error("Serialization error: {0}")]
    Serialization(String),

    #[error("Invalid network profile or URI: {0}")]
    InvalidNetworkProfile(String),

    #[error("Record not found: {0}")]
    NotFound(String),

    #[error("Crypto error: {0}")]
    Crypto(#[from] kybercall_crypto::CryptoError),

    #[error("Signal protocol error: {0}")]
    Signal(#[from] libsignal_protocol::SignalProtocolError),
}

pub type StorageResult<T> = Result<T, StorageError>;
