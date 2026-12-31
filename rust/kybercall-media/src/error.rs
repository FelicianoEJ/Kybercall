use thiserror::Error;

#[derive(Debug, Error)]
pub enum MediaError {
    #[error("Media session already terminated")]
    Terminated,

    #[error("Crypto / SFrame error: {0}")]
    Crypto(#[from] kybercall_crypto::CryptoError),

    #[error("Iroh MoQ transport error: {0}")]
    Transport(String),

    #[error("MoQ session error: {0}")]
    Moq(String),

    #[error("Unauthorized MoQ media session token")]
    UnauthorizedToken,
}

pub type MediaResult<T> = Result<T, MediaError>;
