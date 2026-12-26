//! Wire protocol: MQTT topics, UDP discovery and strict downlink validation.
//!
//! The zControl firmware speaks a single JSON dialect over two transports:
//!
//! - MQTT: `device/<kind>/<mac>/set` (downlink), `/state` and `/sensor` (uplink)
//! - UDP: app broadcasts to `255.255.255.255:10182`, devices broadcast answers
//!   from `:10181`
//!
//! Every command passes through [`Command::encode`], which enforces a whitelist
//! of keys, value ranges, per-device capabilities and the 1023-byte frame limit
//! imposed by the firmware.

use std::collections::BTreeMap;

use serde_json::{Map, Value};

use crate::device::{DeviceKind, MacAddress};
use crate::error::{Error, Result};

/// Port devices listen on for UDP control frames.
pub const UDP_COMMAND_PORT: u16 = 10182;
/// Port apps listen on for UDP discovery and state frames.
pub const UDP_LISTEN_PORT: u16 = 10181;
/// LAN broadcast address used by the UDP transport.
pub const UDP_BROADCAST: &str = "255.255.255.255";
/// Maximum length of a single JSON frame accepted by the firmware.
pub const MAX_FRAME_BYTES: usize = 1023;
/// Discovery request command literal.
pub const DISCOVERY_COMMAND: &str = "device report";

/// MQTT topic category.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TopicKind {
    /// Downlink command topic.
    Set,
    /// Uplink state echo.
    State,
    /// Periodic sensor telemetry.
    Sensor,
}

/// Root of the MQTT topic tree for one device, e.g. `device/ztc1/b0f89311a9cc`.
#[must_use]
pub fn topic_root(kind: DeviceKind, mac: &MacAddress) -> String {
    format!("device/{}/{}", kind.code().to_ascii_lowercase(), mac)
}

/// Downlink command topic for one device.
#[must_use]
pub fn set_topic(kind: DeviceKind, mac: &MacAddress) -> String {
    format!("{}/set", topic_root(kind, mac))
}

/// Uplink state topic for one device.
#[must_use]
pub fn state_topic(kind: DeviceKind, mac: &MacAddress) -> String {
    format!("{}/state", topic_root(kind, mac))
}

/// Periodic sensor topic for one device.
#[must_use]
pub fn sensor_topic(kind: DeviceKind, mac: &MacAddress) -> String {
    format!("{}/sensor", topic_root(kind, mac))
}

/// Wildcard subscription covering every zControl device's state frames.
pub const TOPIC_UPLINK_WILDCARD: &str = "device/+/+/state";

/// Wildcard subscription covering every zControl device's sensor frames.
pub const TOPIC_SENSOR_WILDCARD: &str = "device/+/+/sensor";

/// Parse an MQTT topic into its device kind, MAC and category.
pub fn parse_topic(topic: &str) -> Option<(DeviceKind, MacAddress, TopicKind)> {
    let mut parts = topic.split('/');
    if parts.next()? != "device" {
        return None;
    }
    let code = parts.next()?;
    let mac_str = parts.next()?;
    let suffix = parts.next()?;
    if parts.next().is_some() {
        return None;
    }
    let kind = DeviceKind::from_code(code).ok()?;
    let mac = MacAddress::parse(mac_str).ok()?;
    let topic_kind = match suffix {
        "set" => TopicKind::Set,
        "state" => TopicKind::State,
        "sensor" => TopicKind::Sensor,
        _ => return None,
    };
    Some((kind, mac, topic_kind))
}

/// Number of addressable `plug_N` sockets for a given device family.
#[must_use]
pub const fn socket_count(kind: DeviceKind) -> u8 {
    match kind {
        DeviceKind::Ztc1 => 6,
        DeviceKind::Zdc1 => 2,
        DeviceKind::Zmops | DeviceKind::S3 => 1,
        _ => 0,
    }
}

/// One of the five `task_0..4` timer slots attached to a socket.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TimerSlot {
    /// Socket index (`plug_N`), 0-based.
    pub plug: u8,
    /// Timer slot index (`task_N`), 0..=4.
    pub index: u8,
    /// Hour of day, 0..=23.
    pub hour: u8,
    /// Minute of hour, 0..=59.
    pub minute: u8,
    /// Repeat bitmask: bit0=Monday .. bit6=Sunday; `0` means one-shot.
    pub repeat: u8,
    /// `true` powers the socket on, `false` powers it off.
    pub action: bool,
    /// Whether the timer is active.
    pub on: bool,
}

impl TimerSlot {
    /// Validate every field against the firmware's timer constraints.
    pub fn validate(&self, kind: DeviceKind) -> Result<()> {
        if self.plug >= socket_count(kind) {
            return Err(Error::RejectedCommand(format!(
                "timer plug {} out of range for {}",
                self.plug,
                kind.code()
            )));
        }
        if self.index > 4 {
            return Err(Error::RejectedCommand(format!(
                "timer index {} out of range (0..=4)",
                self.index
            )));
        }
        if self.hour > 23 || self.minute > 59 {
            return Err(Error::RejectedCommand("timer time out of range".to_owned()));
        }
        if self.repeat > 0x7f {
            return Err(Error::RejectedCommand(
                "timer repeat must be a 7-bit weekday mask".to_owned(),
            ));
        }
        Ok(())
    }

    fn to_value(&self) -> Value {
        serde_json::json!({
            "hour": self.hour,
            "minute": self.minute,
            "repeat": self.repeat,
            "action": u8::from(self.action),
            "on": u8::from(self.on),
        })
    }
}

/// Nested `setting` payload shared across device families.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Setting {
    /// Rename the device or a socket, max 32 UTF-8 bytes.
    pub name: Option<String>,
    /// MQTT broker hostname or IP, must not contain `@`.
    pub mqtt_uri: Option<String>,
    /// MQTT broker port.
    pub mqtt_port: Option<u16>,
    /// MQTT username.
    pub mqtt_user: Option<String>,
    /// MQTT password.
    pub mqtt_password: Option<String>,
    /// Direct OTA firmware URL (no `@`, no redirect).
    pub ota_url: Option<String>,
    /// Activation code (`lock` field on zTC1 v0.10.3+).
    pub activation_code: Option<String>,
}

/// Whitelisted downlink commands.
#[derive(Debug, Clone, PartialEq)]
pub enum Command {
    /// Set `plug_N.on` to `1` or `0`.
    Plug {
        /// Zero-based socket index, or 6 for the whole strip.
        index: u8,
        /// Whether to switch the socket on.
        on: bool,
    },
    /// Rename `plug_N`.
    PlugName {
        /// Zero-based socket index, or 6 for the whole strip.
        index: u8,
        /// New display name (1..=32 bytes).
        name: String,
    },
    /// Write one full timer slot (all fields are mandatory in the firmware).
    Timer(TimerSlot),
    /// Enable/disable child lock (button input ignored).
    ChildLock(bool),
    /// Enable/disable night LED mode.
    LedLock(bool),
    /// Power calibration multiplier, 0.01..=10.0.
    PowerCalibration(f32),
    /// Reboot the device (`cmd: "restart"`).
    Restart,
    /// Query a whitelisted field by sending `null`.
    Query(&'static str),
    /// Apply device-level settings or OTA.
    Setting(Setting),
    /// Set zM1 / zClock / zRGBW brightness, 0..=4.
    Brightness(u8),
    /// Set zM1 sensor report interval in seconds (`interval`, 1..=3600).
    Interval(u16),
    /// Set zA1 fan speed, 0..=3.
    FanSpeed(u8),
    /// Trigger a ButtonMate test pulse (DIY firmware extension).
    ButtonTest,
    /// Start an OTA upgrade from a direct `.bin` URL (`setting.ota`).
    Ota {
        /// Direct `http(s)://` URL of the `.bin` firmware.
        url: String,
    },
    /// Submit an activation code (`lock` field on zTC1 v0.10.3+).
    Activate {
        /// Personal activation code bound to the device MAC.
        code: String,
    },
    /// Broadcast `{"cmd":"device report"}` to discover devices.
    Discovery,
}

const QUERYABLE_FIELDS: &[&str] = &[
    "power",
    "total_time",
    "ssid",
    "version",
    "lock",
    "name",
    "child_lock",
    "led_lock",
    "power_calibration",
    "interval",
];

impl Command {
    /// Whether this command is valid for the target hardware family.
    #[must_use]
    pub fn allowed_for(&self, kind: DeviceKind) -> bool {
        match self {
            Self::Plug { .. }
            | Self::PlugName { .. }
            | Self::Timer(_)
            | Self::ChildLock(_)
            | Self::LedLock(_)
            | Self::PowerCalibration(_)
            | Self::Restart => socket_count(kind) > 0,
            Self::Brightness(_) => kind.has_brightness(),
            Self::Interval(_) => matches!(kind, DeviceKind::Zm1),
            Self::FanSpeed(_) => kind == DeviceKind::Za1,
            Self::ButtonTest => kind == DeviceKind::ButtonMate,
            Self::Ota { .. } | Self::Activate { .. } | Self::Query(_) | Self::Setting(_) | Self::Discovery => true,
        }
    }

    /// Validate and encode a command into a firmware-compatible JSON frame.
    pub fn encode(&self, mac: &MacAddress, kind: DeviceKind) -> Result<Value> {
        if !self.allowed_for(kind) {
            return Err(Error::RejectedCommand(format!(
                "command {self:?} is not supported by {}",
                kind.code()
            )));
        }

        let mut root = Map::new();
        root.insert("mac".to_owned(), Value::String(mac.to_string()));

        match self {
            Self::Discovery => {
                root.insert("cmd".to_owned(), Value::String(DISCOVERY_COMMAND.to_owned()));
            }
            Self::Plug { index, on } => {
                let max = socket_count(kind);
                if *index >= max {
                    return Err(Error::RejectedCommand(format!(
                        "plug index {index} out of range for {} (0..{})",
                        kind.code(),
                        max - 1
                    )));
                }
                root.insert(format!("plug_{index}"), serde_json::json!({ "on": u8::from(*on) }));
            }
            Self::PlugName { index, name } => {
                let max = socket_count(kind);
                if *index >= max {
                    return Err(Error::RejectedCommand(format!("plug index {index} out of range")));
                }
                validate_name(name)?;
                root.insert(
                    format!("plug_{index}"),
                    serde_json::json!({ "setting": { "name": name } }),
                );
            }
            Self::Timer(slot) => {
                slot.validate(kind)?;
                let mut task = Map::new();
                task.insert(format!("task_{}", slot.index), slot.to_value());
                let mut plug = Map::new();
                plug.insert("setting".to_owned(), Value::Object(task));
                root.insert(format!("plug_{}", slot.plug), Value::Object(plug));
            }
            Self::ChildLock(on) => {
                root.insert("child_lock".to_owned(), Value::from(u8::from(*on)));
            }
            Self::LedLock(on) => {
                root.insert("led_lock".to_owned(), Value::from(u8::from(*on)));
            }
            Self::PowerCalibration(factor) => {
                if !factor.is_finite() || !(0.01..=10.0).contains(factor) {
                    return Err(Error::RejectedCommand(
                        "power calibration must be finite and within 0.01..=10.0".to_owned(),
                    ));
                }
                root.insert("power_calibration".to_owned(), Value::from(*factor));
            }
            Self::Restart => {
                root.insert("cmd".to_owned(), Value::String("restart".to_owned()));
            }
            Self::Query(field) => {
                if !QUERYABLE_FIELDS.contains(field) {
                    return Err(Error::RejectedCommand(format!(
                        "field {field:?} is not on the query whitelist"
                    )));
                }
                root.insert((*field).to_owned(), Value::Null);
            }
            Self::Setting(setting) => {
                if let Some(code) = &setting.activation_code {
                    root.insert("lock".to_owned(), Value::String(code.clone()));
                }
                let mut nested = Map::new();
                if let Some(name) = &setting.name {
                    validate_name(name)?;
                    nested.insert("name".to_owned(), Value::String(name.clone()));
                }
                if let Some(uri) = &setting.mqtt_uri {
                    if uri.trim().is_empty() || uri.contains('@') {
                        return Err(Error::RejectedCommand("invalid mqtt_uri".to_owned()));
                    }
                    nested.insert("mqtt_uri".to_owned(), Value::String(uri.clone()));
                }
                if let Some(port) = setting.mqtt_port {
                    if port == 0 {
                        return Err(Error::RejectedCommand("invalid mqtt_port".to_owned()));
                    }
                    nested.insert("mqtt_port".to_owned(), Value::from(port));
                }
                if let Some(user) = &setting.mqtt_user {
                    nested.insert("mqtt_user".to_owned(), Value::String(user.clone()));
                }
                if let Some(password) = &setting.mqtt_password {
                    nested.insert("mqtt_password".to_owned(), Value::String(password.clone()));
                }
                if let Some(url) = &setting.ota_url {
                    validate_ota_url(url)?;
                    nested.insert("ota".to_owned(), Value::String(url.clone()));
                }
                if !nested.is_empty() {
                    root.insert("setting".to_owned(), Value::Object(nested));
                }
            }
            Self::Brightness(level) => {
                if *level > 4 {
                    return Err(Error::RejectedCommand(
                        "brightness must be within 0..=4".to_owned(),
                    ));
                }
                root.insert("brightness".to_owned(), Value::from(*level));
            }
            Self::Interval(seconds) => {
                if !(1..=3600).contains(seconds) {
                    return Err(Error::RejectedCommand(
                        "interval must be within 1..=3600 seconds".to_owned(),
                    ));
                }
                root.insert("interval".to_owned(), Value::from(*seconds));
            }
            Self::FanSpeed(level) => {
                if *level > 3 {
                    return Err(Error::RejectedCommand("fan speed must be within 0..=3".to_owned()));
                }
                root.insert("fan".to_owned(), Value::from(*level));
            }
            Self::ButtonTest => {
                root.insert("button".to_owned(), serde_json::json!({ "test": 1 }));
            }
            Self::Ota { url } => {
                validate_ota_url(url)?;
                let mut nested = Map::new();
                nested.insert("ota".to_owned(), Value::String(url.clone()));
                root.insert("setting".to_owned(), Value::Object(nested));
            }
            Self::Activate { code } => {
                validate_activation_code(code)?;
                root.insert("lock".to_owned(), Value::String(code.clone()));
            }
        }

        let value = Value::Object(root);
        let bytes = serde_json::to_vec(&value)?;
        if bytes.len() > MAX_FRAME_BYTES {
            return Err(Error::RejectedCommand(format!(
                "encoded frame is {} bytes, firmware limit is {MAX_FRAME_BYTES}",
                bytes.len()
            )));
        }
        Ok(value)
    }

    /// Fully qualified MQTT topic for this command.
    pub fn topic(&self, mac: &MacAddress, kind: DeviceKind) -> String {
        set_topic(kind, mac)
    }
}

fn validate_name(name: &str) -> Result<()> {
    if name.is_empty() || name.len() > 32 || name.chars().any(char::is_control) {
        return Err(Error::RejectedCommand(
            "name must be 1..=32 bytes without control characters".to_owned(),
        ));
    }
    Ok(())
}

/// Validate a direct OTA firmware URL: plain http(s), no `@`, no whitespace.
pub fn validate_ota_url(url: &str) -> Result<()> {
    if !(url.starts_with("http://") || url.starts_with("https://"))
        || url.contains('@')
        || url.chars().any(char::is_whitespace)
        || url.len() > 256
    {
        return Err(Error::RejectedCommand(
            "ota_url must be a plain http(s) URL without '@' or whitespace".to_owned(),
        ));
    }
    Ok(())
}

/// Validate an activation code supplied by the author's self-service page.
pub fn validate_activation_code(code: &str) -> Result<()> {
    if code.trim().is_empty() || code.len() > 64 || code.chars().any(char::is_control) {
        return Err(Error::RejectedCommand(
            "activation code must be 1..=64 characters without control characters".to_owned(),
        ));
    }
    Ok(())
}

/// A decoded uplink frame (state echo or sensor report).
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize)]
pub struct Frame {
    /// Source device MAC.
    pub mac: MacAddress,
    /// Device family inferred from the MQTT topic or `type_name` field.
    pub kind: DeviceKind,
    /// Reported display name, if any.
    pub name: Option<String>,
    /// Reported IP address, if any.
    pub ip: Option<String>,
    /// Reported firmware version, if any.
    pub version: Option<String>,
    /// Complete JSON object, retained for raw inspection.
    pub payload: Map<String, Value>,
}

impl Frame {
    /// Decode a JSON frame and verify that the mandatory `mac` field is valid.
    pub fn decode(raw: &[u8], kind: DeviceKind) -> Result<Self> {
        let value: Value = serde_json::from_slice(raw)?;
        let payload = value.as_object().cloned().ok_or_else(|| {
            Error::RejectedCommand("uplink frame must be a JSON object".to_owned())
        })?;
        let mac_raw = payload
            .get("mac")
            .and_then(Value::as_str)
            .ok_or_else(|| Error::RejectedCommand("uplink frame missing 'mac'".to_owned()))?;
        let mac = MacAddress::parse(mac_raw)?;
        if mac.as_str() != mac_raw {
            return Err(Error::RejectedCommand(
                "uplink 'mac' must be a 12-digit lowercase hex string".to_owned(),
            ));
        }
        let str_field = |key: &str| {
            payload
                .get(key)
                .and_then(Value::as_str)
                .map(ToOwned::to_owned)
        };
        Ok(Self {
            mac,
            kind,
            name: str_field("name"),
            ip: str_field("ip"),
            version: str_field("version"),
            payload,
        })
    }

    /// Flatten nested JSON into dotted telemetry keys (`plug_0.on`, `power`, ...)
    /// and normalize zM1's firmware field aliases to canonical numeric keys.
    #[must_use]
    pub fn telemetry(&self) -> BTreeMap<String, Value> {
        let mut out = BTreeMap::new();
        flatten(&self.payload, "", &mut out);
        normalize_telemetry(&mut out);
        out
    }
}

/// zM1 v0.1.4 reports sensor data as **string** fields named `PM25` and
/// `formaldehyde` (e.g. `{"mac":"…","temperature":"23.5","humidity":"46.0",
/// "formaldehyde":"0.03","PM25":"12"}`), while the App's overview, trend
/// history and summary operate on numeric `pm25` / `hcho` keys.
///
/// Only top-level keys are rewritten so nested `za1.PM25` / `za1.formaldehyde`
/// linkage threshold arrays keep their original wire semantics.
fn normalize_telemetry(telemetry: &mut BTreeMap<String, Value>) {
    const ALIASES: &[(&str, &str)] = &[
        ("PM25", "pm25"),
        ("pm2.5", "pm25"),
        ("formaldehyde", "hcho"),
        ("HCHO", "hcho"),
    ];
    for (alias, canonical) in ALIASES {
        if let Some(raw) = telemetry.remove(*alias) {
            let value = numeric_sensor_value(&raw).map_or(raw, Value::from);
            // A canonical key in the same frame wins over the firmware alias.
            telemetry.entry((*canonical).to_owned()).or_insert(value);
        }
    }
    for canonical in ["pm25", "hcho"] {
        if let Some(raw) = telemetry.get(canonical) {
            if let Some(number) = numeric_sensor_value(raw) {
                telemetry.insert(canonical.to_owned(), Value::from(number));
            }
        }
    }
}

fn numeric_sensor_value(value: &Value) -> Option<f64> {
    let number = match value {
        Value::Number(n) => n.as_f64()?,
        Value::String(s) => s.trim().parse::<f64>().ok()?,
        _ => return None,
    };
    // Reject negative / non-finite sensor readings (e.g. a failed sensor).
    number.is_finite().then_some(number).filter(|n| *n >= 0.0)
}

fn flatten(map: &Map<String, Value>, prefix: &str, out: &mut BTreeMap<String, Value>) {
    for (key, value) in map {
        if matches!(key.as_str(), "mac" | "cmd" | "type" | "type_name" | "setting") {
            continue;
        }
        let path = if prefix.is_empty() {
            key.clone()
        } else {
            format!("{prefix}.{key}")
        };
        match value {
            Value::Object(nested) => flatten(nested, &path, out),
            Value::Null => {}
            other => {
                out.insert(path, other.clone());
            }
        }
    }
}

/// Device announcement returned by `{"cmd":"device report"}`.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct Discovery {
    /// Hardware MAC.
    pub mac: MacAddress,
    /// Parsed device family.
    pub kind: DeviceKind,
    /// Reported display name.
    pub name: String,
    /// LAN IP reported by the device.
    pub ip: Option<String>,
}

impl Discovery {
    /// Decode a discovery reply from UDP or MQTT.
    pub fn decode(raw: &[u8]) -> Result<Self> {
        let value: Value = serde_json::from_slice(raw)?;
        let map = value.as_object().ok_or_else(|| {
            Error::RejectedCommand("discovery frame must be a JSON object".to_owned())
        })?;
        let mac_raw = map
            .get("mac")
            .and_then(Value::as_str)
            .ok_or_else(|| Error::RejectedCommand("discovery frame missing 'mac'".to_owned()))?;
        let mac = MacAddress::parse(mac_raw)?;
        let code = map.get("type_name").and_then(Value::as_str);
        let kind = match code {
            Some(code) => DeviceKind::from_code(code)?,
            None => match map.get("type").and_then(Value::as_u64) {
                Some(1) => DeviceKind::Ztc1,
                // zM1 reports type=4 (some firmware builds omit `type_name`).
                Some(4) => DeviceKind::Zm1,
                Some(other) => return Err(Error::UnsupportedKind(format!("type={other}"))),
                None => return Err(Error::UnsupportedKind("missing type_name".to_owned())),
            },
        };
        Ok(Self {
            mac,
            kind,
            name: map
                .get("name")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_owned(),
            ip: map.get("ip").and_then(Value::as_str).map(ToOwned::to_owned),
        })
    }
}

/// Whether a raw JSON frame is the broadcast discovery request.
#[must_use]
pub fn is_discovery_request(raw: &[u8]) -> bool {
    serde_json::from_slice::<Value>(raw)
        .ok()
        .and_then(|v| v.get("cmd").and_then(Value::as_str).map(str::to_owned))
        .as_deref()
        == Some(DISCOVERY_COMMAND)
}
