#![warn(
    missing_docs,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::pedantic
)]

//! zControl protocol core.
//!
//! Re-implements the control plane used by the zControl family of custom
//! firmwares for Phicomm legacy hardware (TC1 / DC1 / A1 / M1 / S7 / MOPS).
//! All downlink commands are validated against a strict whitelist before they
//! can reach a device.

pub mod controller;
pub mod device;
pub mod error;
pub mod history;
pub mod protocol;
pub mod provisioning;
pub mod transport;

#[cfg(feature = "jni")]
pub mod jni;

pub use controller::{Controller, TelemetryPoint, TransportMode};
pub use device::{DeviceKind, DeviceState, MacAddress};
pub use error::{Error, Result};
pub use history::{HistoryQuery, HistoryRange, HistoryRecord, HistoryStore, MemoryStore};
#[cfg(feature = "sqlite")]
pub use history::SqliteStore;
pub use protocol::{
    Command, Discovery, Frame, Setting, TimerSlot, parse_topic, sensor_topic, set_topic,
    state_topic, topic_root,
};
pub use provisioning::{
    ActivationFlow, ActivationState, OtaFlow, OtaState, ProvisionGuide, ProvisionStep, guide_all,
    guide_for, guide_for_code, is_ota_progress_key,
};
pub use transport::{Inbound, MqttConfig, UdpTransport};
