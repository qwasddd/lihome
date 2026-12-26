//! Typed error surface for the zControl core.

use thiserror::Error;

/// Errors returned by protocol, transport and controller operations.
#[derive(Debug, Error)]
pub enum Error {
    /// MAC address is not 12 hexadecimal characters.
    #[error("invalid MAC address: {0}")]
    InvalidMac(String),

    /// Device model is not part of the zControl family.
    #[error("unsupported device kind: {0}")]
    UnsupportedKind(String),

    /// Command failed whitelist validation or does not apply to the target.
    #[error("command rejected: {0}")]
    RejectedCommand(String),

    /// JSON frame could not be encoded or decoded.
    #[error("protocol codec failure: {0}")]
    Codec(#[from] serde_json::Error),

    /// Network / broker level failure.
    #[error("transport failure: {0}")]
    Transport(String),

    /// Target MAC is not registered in the controller.
    #[error("device not registered: {0}")]
    DeviceNotFound(String),
}

/// Convenience result alias.
pub type Result<T> = std::result::Result<T, Error>;
