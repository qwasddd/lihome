//! Device identities and runtime state.

use std::collections::BTreeMap;
use std::fmt;
use std::str::FromStr;

use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};

/// Supported zControl hardware families.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeviceKind {
    /// Phicomm TC1 power strip, hardware revision a1.
    Ztc1,
    /// Phicomm DC1 power strip.
    Zdc1,
    /// Phicomm M1 air quality monitor.
    Zm1,
    /// Phicomm A1 air purifier.
    Za1,
    /// Phicomm S7 body scale (weight only).
    Zs7,
    /// MOPS smart plug.
    Zmops,
    /// ESP8266 RGBW bulb.
    Zrgbw,
    /// DIY wall-switch companion.
    ButtonMate,
    /// DIY TM1628 clock.
    Zclock,
    /// S3 smart power strip flashed with ESPHome speaking the zControl UDP dialect.
    S3,
}

impl DeviceKind {
    /// Return the short protocol prefix used by discovery frames.
    #[must_use]
    pub const fn code(self) -> &'static str {
        match self {
            Self::Ztc1 => "zTC1",
            Self::Zdc1 => "zDC1",
            Self::Zm1 => "zM1",
            Self::Za1 => "zA1",
            Self::Zs7 => "zS7",
            Self::Zmops => "zMOPS",
            Self::Zrgbw => "zRGBW",
            Self::ButtonMate => "ButtonMate",
            Self::Zclock => "zClock",
            Self::S3 => "S3",
        }
    }

    /// Parse a protocol prefix into a known device kind (case-insensitive,
    /// so lowercase MQTT topics such as `device/zm1/<mac>/sensor` resolve).
    pub fn from_code(code: &str) -> Result<Self> {
        const ALL: [DeviceKind; 10] = [
            DeviceKind::Ztc1,
            DeviceKind::Zdc1,
            DeviceKind::Zm1,
            DeviceKind::Za1,
            DeviceKind::Zs7,
            DeviceKind::Zmops,
            DeviceKind::Zrgbw,
            DeviceKind::ButtonMate,
            DeviceKind::Zclock,
            DeviceKind::S3,
        ];
        ALL.into_iter()
            .find(|kind| code.eq_ignore_ascii_case(kind.code()))
            .ok_or_else(|| Error::UnsupportedKind(code.to_owned()))
    }

    /// Whether the device exposes switchable sockets.
    #[must_use]
    pub const fn has_sockets(self) -> bool {
        matches!(self, Self::Ztc1 | Self::Zdc1 | Self::Zmops | Self::S3)
    }

    /// Whether the device exposes a 0..=4 brightness level.
    #[must_use]
    pub const fn has_brightness(self) -> bool {
        matches!(self, Self::Zm1 | Self::Zclock | Self::Zrgbw)
    }

    /// Consumer-facing Chinese hardware name used in the App instead of the
    /// firmware's `CODE_XXXX` default name.
    #[must_use]
    pub const fn display_name(self) -> &'static str {
        match self {
            Self::Ztc1 => "斐讯智能排插 TC1",
            Self::Zdc1 => "斐讯智能排插 DC1",
            Self::Zm1 => "斐讯空气检测仪",
            Self::Za1 => "斐讯空气净化器",
            Self::Zs7 => "斐讯体重秤",
            Self::Zmops => "MOPS 智能插座",
            Self::Zrgbw => "RGBW 彩灯",
            Self::ButtonMate => "按键伴侣",
            Self::Zclock => "数码管时钟",
            Self::S3 => "S3 智能排插",
        }
    }

    /// Whether a reported name is a firmware-generated default rather than a
    /// user-customized label.
    #[must_use]
    pub fn is_default_name(self, name: &str) -> bool {
        let trimmed = name.trim();
        if trimmed.is_empty() {
            return true;
        }
        let lower = trimmed.to_ascii_lowercase();
        let code = self.code().to_ascii_lowercase();
        if lower == code {
            return true;
        }
        if let Some(rest) = lower.strip_prefix(&code) {
            if rest.starts_with(['_', '-', ' ']) {
                return true;
            }
        }
        match self {
            Self::Zm1 => {
                lower.starts_with("zm1")
                    || trimmed.contains("悟空")
                    || lower == "m1"
            }
            Self::Zs7 => lower.starts_with("zs7"),
            Self::S3 => lower == "s3" || trimmed == "S3 排插",
            _ => false,
        }
    }

    /// Map a firmware-reported name to the canonical Chinese display name when
    /// the reported value is still a firmware default (or empty).
    #[must_use]
    pub fn canonical_name(self, reported: &str) -> String {
        if self.is_default_name(reported) {
            self.display_name().to_owned()
        } else {
            reported.trim().to_owned()
        }
    }
}

/// Normalized 12-digit lowercase hexadecimal MAC address.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(transparent)]
pub struct MacAddress(String);

impl MacAddress {
    /// Normalize separators and casing, rejecting anything but 12 hex digits.
    pub fn parse(input: &str) -> Result<Self> {
        let mut clean = String::with_capacity(12);
        for ch in input.chars() {
            if ch.is_ascii_hexdigit() {
                clean.push(ch.to_ascii_lowercase());
            } else if !matches!(ch, ':' | '-' | '.' | ' ') {
                return Err(Error::InvalidMac(input.to_owned()));
            }
        }
        if clean.len() != 12 {
            return Err(Error::InvalidMac(input.to_owned()));
        }
        Ok(Self(clean))
    }

    /// Borrow the normalized MAC string.
    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Display for MacAddress {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl FromStr for MacAddress {
    type Err = Error;

    fn from_str(s: &str) -> Result<Self> {
        Self::parse(s)
    }
}

/// Aggregated view of one device instance.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct DeviceState {
    /// Unique hardware address.
    pub mac: MacAddress,
    /// Hardware family.
    pub kind: DeviceKind,
    /// User-assigned display name.
    pub name: String,
    /// Whether the device reported in recently.
    pub online: bool,
    /// Last observed LAN address.
    pub ip: Option<String>,
    /// Custom firmware version, if reported.
    pub firmware: Option<String>,
    /// Kind-specific telemetry (socket states, PM2.5, brightness, ...).
    #[serde(default)]
    pub telemetry: BTreeMap<String, serde_json::Value>,
}

impl DeviceState {
    /// Construct a minimal offline state for a newly registered device.
    #[must_use]
    pub fn new(mac: MacAddress, kind: DeviceKind) -> Self {
        let name = kind.display_name().to_owned();
        Self {
            mac,
            kind,
            name,
            online: false,
            ip: None,
            firmware: None,
            telemetry: BTreeMap::new(),
        }
    }

    /// Merge telemetry fields from a state or sensor frame.
    pub fn merge_telemetry(&mut self, patch: BTreeMap<String, serde_json::Value>) {
        self.telemetry.extend(patch);
    }
}
