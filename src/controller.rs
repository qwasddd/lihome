//! Device registry, telemetry history and command state machine.
//!
//! [`Controller`] is the single entry point used by a UI or daemon: register
//! devices, feed inbound frames with [`Controller::ingest`], and issue whitelisted
//! commands with [`Controller::command`]. It can operate purely in memory
//! (`Offline`) for tests and previews, or attach a UDP / MQTT transport.

use std::collections::BTreeMap;
use std::time::{SystemTime, UNIX_EPOCH};

use serde_json::Value;

use crate::device::{DeviceKind, DeviceState, MacAddress};
use crate::error::{Error, Result};
use crate::history::{HistoryQuery, HistoryRecord, HistoryStore};
use crate::protocol::{self, Command, set_topic};
use crate::transport::{Inbound, MqttConfig, MqttTransport, UdpTransport};

/// Maximum samples kept per `(device, field)` history series.
pub const MAX_HISTORY_POINTS: usize = 720;

/// Numeric telemetry fields recorded into trend history.
const HISTORY_FIELDS: &[&str] = &[
    "power",
    "temperature",
    "humidity",
    "pm25",
    "hcho",
    "weight",
    "fan",
    "brightness",
    "total_time",
    "ota_progress",
    "voltage",
    "current",
    "energy",
];

/// Active transport for downlink commands.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TransportMode {
    /// Validation and state tracking only; no network I/O.
    Offline,
    /// LAN UDP broadcast (10181 / 10182).
    Udp,
    /// Self-hosted MQTT broker.
    Mqtt,
}

/// One timestamped numeric sample for trend charts.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TelemetryPoint {
    /// Unix timestamp in seconds.
    pub timestamp_secs: u64,
    /// Sample value.
    pub value: f64,
}

/// Current Unix timestamp in seconds.
#[must_use]
pub fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

type HistoryMap = BTreeMap<(MacAddress, String), Vec<TelemetryPoint>>;

/// In-memory zControl device controller.
pub struct Controller {
    devices: BTreeMap<MacAddress, DeviceState>,
    last_seen: BTreeMap<MacAddress, u64>,
    history: HistoryMap,
    store: Option<Box<dyn HistoryStore>>,
    mode: TransportMode,
    udp: Option<UdpTransport>,
    mqtt: Option<MqttTransport>,
}

impl Default for Controller {
    fn default() -> Self {
        Self::new()
    }
}

impl Controller {
    /// Create an offline controller with an empty registry.
    #[must_use]
    pub fn new() -> Self {
        Self {
            devices: BTreeMap::new(),
            last_seen: BTreeMap::new(),
            history: BTreeMap::new(),
            store: None,
            mode: TransportMode::Offline,
            udp: None,
            mqtt: None,
        }
    }

    /// Create a controller bound to the zControl UDP broadcast ports.
    pub async fn with_udp() -> Result<Self> {
        let mut ctrl = Self::new();
        ctrl.set_udp(UdpTransport::bind().await?).await;
        Ok(ctrl)
    }

    /// Create a controller connected to a self-hosted MQTT broker.
    pub async fn with_mqtt(config: &MqttConfig) -> Result<Self> {
        let mut ctrl = Self::new();
        ctrl.set_mqtt(config).await?;
        Ok(ctrl)
    }

    /// Switch to UDP broadcast transport.
    pub async fn set_udp(&mut self, transport: UdpTransport) -> TransportMode {
        self.mqtt = None;
        self.udp = Some(transport);
        self.mode = TransportMode::Udp;
        self.mode
    }

    /// Switch to MQTT transport and subscribe to all uplink topics.
    pub async fn set_mqtt(&mut self, config: &MqttConfig) -> Result<TransportMode> {
        let transport = MqttTransport::connect(config)?;
        transport.subscribe_uplinks().await?;
        self.udp = None;
        self.mqtt = Some(transport);
        self.mode = TransportMode::Mqtt;
        Ok(self.mode)
    }

    /// Detach all network transports.
    pub fn set_offline(&mut self) {
        self.udp = None;
        self.mqtt = None;
        self.mode = TransportMode::Offline;
    }

    /// Active transport mode.
    #[must_use]
    pub const fn mode(&self) -> TransportMode {
        self.mode
    }

    /// Register a device, or update the display name of an existing one.
    pub fn register(
        &mut self,
        mac: MacAddress,
        kind: DeviceKind,
        name: Option<String>,
    ) -> &DeviceState {
        let state = self
            .devices
            .entry(mac.clone())
            .or_insert_with(|| DeviceState::new(mac, kind));
        state.kind = kind;
        if let Some(name) = name.filter(|n| !n.is_empty()) {
            // Never overwrite an existing user label with a firmware default.
            if !kind.is_default_name(&name) || kind.is_default_name(&state.name) {
                state.name = kind.canonical_name(&name);
            }
        }
        state
    }

    /// Forget a device and its history.
    pub fn remove(&mut self, mac: &MacAddress) -> Option<DeviceState> {
        self.last_seen.remove(mac);
        self.history.retain(|(key, _), _| key != mac);
        self.devices.remove(mac)
    }

    /// Look up one device.
    #[must_use]
    pub fn device(&self, mac: &MacAddress) -> Option<&DeviceState> {
        self.devices.get(mac)
    }

    /// Snapshot of all registered devices, ordered by MAC.
    #[must_use]
    pub fn devices(&self) -> Vec<DeviceState> {
        self.devices.values().cloned().collect()
    }

    /// Recorded in-memory trend samples for one device and telemetry field.
    #[must_use]
    pub fn history(&self, mac: &MacAddress, field: &str) -> &[TelemetryPoint] {
        self.history
            .get(&(mac.clone(), field.to_owned()))
            .map_or(&[], Vec::as_slice)
    }

    /// Attach a persistent store, backfilling it with already observed samples.
    pub fn attach_store(&mut self, mut store: Box<dyn HistoryStore>) -> Result<()> {
        for ((mac, field), points) in &self.history {
            for point in points {
                store.append(&HistoryRecord {
                    mac: mac.clone(),
                    field: field.clone(),
                    timestamp_secs: point.timestamp_secs,
                    value: point.value,
                    source: Some("backfill".to_owned()),
                })?;
            }
        }
        self.store = Some(store);
        Ok(())
    }

    /// Whether a persistent history store is attached.
    #[must_use]
    pub const fn has_store(&self) -> bool {
        self.store.is_some()
    }

    /// Query history from the persistent store, or fall back to in-memory samples.
    pub fn history_from_store(&self, query: &HistoryQuery) -> Result<Vec<HistoryRecord>> {
        if let Some(store) = &self.store {
            return store.query(query);
        }
        let points = self.history(&query.mac, &query.field);
        let mut picked: Vec<&TelemetryPoint> = points
            .iter()
            .filter(|p| p.timestamp_secs >= query.from_secs && p.timestamp_secs <= query.to_secs)
            .collect();
        picked.reverse();
        picked.truncate(query.limit);
        picked.reverse();
        Ok(picked
            .into_iter()
            .map(|p| HistoryRecord {
                mac: query.mac.clone(),
                field: query.field.clone(),
                timestamp_secs: p.timestamp_secs,
                value: p.value,
                source: None,
            })
            .collect())
    }

    /// Ingest an inbound frame or discovery reply, updating state and history.
    ///
    /// Unknown MACs are auto-registered from the frame so that telemetry is
    /// never silently dropped; commands still require explicit registration.
    pub fn ingest(&mut self, inbound: Inbound) -> Result<MacAddress> {
        let now = now_secs();
        let source = match &inbound {
            Inbound::State(_) => "state",
            Inbound::Sensor(_) => "sensor",
            Inbound::Udp(_) => "udp",
            Inbound::Discovery(_) => "discovery",
        };
        match inbound {
            Inbound::Discovery(discovery) => {
                self.register(
                    discovery.mac.clone(),
                    discovery.kind,
                    (!discovery.name.is_empty()).then_some(discovery.name),
                );
                if let Some(state) = self.devices.get_mut(&discovery.mac) {
                    state.online = true;
                    state.ip = discovery.ip;
                }
                self.last_seen.insert(discovery.mac.clone(), now);
                Ok(discovery.mac)
            }
            Inbound::State(frame) | Inbound::Sensor(frame) | Inbound::Udp(frame) => {
                let state = self
                    .devices
                    .entry(frame.mac.clone())
                    .or_insert_with(|| DeviceState::new(frame.mac.clone(), frame.kind));
                state.online = true;
                if let Some(ip) = frame.ip.as_ref() {
                    state.ip = Some(ip.clone());
                }
                if let Some(version) = frame.version.as_ref() {
                    state.firmware = Some(version.clone());
                }
                if let Some(name) = frame.name.as_ref() {
                    let canonical = frame.kind.canonical_name(name);
                    if !frame.kind.is_default_name(name) || frame.kind.is_default_name(&state.name) {
                        state.name = canonical;
                    }
                }
                let telemetry = frame.telemetry();
                Self::record_history(&mut self.history, &frame.mac, &telemetry, now);
                if let Some(store) = self.store.as_mut() {
                    for field in HISTORY_FIELDS {
                        if let Some(value) = telemetry.get(*field).and_then(numeric_value) {
                            store.append(&HistoryRecord {
                                mac: frame.mac.clone(),
                                field: (*field).to_owned(),
                                timestamp_secs: now,
                                value,
                                source: Some(source.to_owned()),
                            })?;
                        }
                    }
                }
                state.merge_telemetry(telemetry);
                self.last_seen.insert(frame.mac.clone(), now);
                Ok(frame.mac)
            }
        }
    }

    /// Mark devices that have not reported within `timeout_secs` as offline.
    /// Returns the number of devices whose status changed.
    pub fn expire_stale(&mut self, timeout_secs: u64) -> usize {
        let now = now_secs();
        let mut changed = 0;
        for (mac, state) in &mut self.devices {
            let fresh = self
                .last_seen
                .get(mac)
                .is_some_and(|seen| now.saturating_sub(*seen) < timeout_secs);
            if state.online && !fresh {
                state.online = false;
                changed += 1;
            }
        }
        changed
    }

    /// Validate a command and produce the exact `(topic, JSON)` to be sent,
    /// without performing any network I/O.
    pub fn pending_command(
        &self,
        mac: &MacAddress,
        command: Command,
    ) -> Result<(String, Value)> {
        let device = self
            .devices
            .get(mac)
            .ok_or_else(|| Error::DeviceNotFound(mac.to_string()))?;
        let payload = command.encode(mac, device.kind)?;
        let topic = command.topic(mac, device.kind);
        Ok((topic, payload))
    }

    /// Validate, encode and transmit one command over the active transport.
    /// Returns the frame that was sent for logging.
    pub async fn command(&self, mac: &MacAddress, command: Command) -> Result<Value> {
        let (topic, payload) = self.pending_command(mac, command)?;
        match self.mode {
            TransportMode::Offline => Err(Error::Transport(
                "no transport attached; use pending_command() to inspect the frame".to_owned(),
            )),
            TransportMode::Udp => {
                let udp = self.udp.as_ref().ok_or_else(|| {
                    Error::Transport("UDP transport is not available".to_owned())
                })?;
                udp.send(&payload).await?;
                Ok(payload)
            }
            TransportMode::Mqtt => {
                let mqtt = self.mqtt.as_ref().ok_or_else(|| {
                    Error::Transport("MQTT transport is not available".to_owned())
                })?;
                mqtt.publish(&topic, &payload).await?;
                Ok(payload)
            }
        }
    }

    /// Receive the next frame on the active transport and ingest it.
    pub async fn next_inbound(&mut self) -> Result<Inbound> {
        let inbound = match self.mode {
            TransportMode::Offline => {
                return Err(Error::Transport("no transport attached".to_owned()));
            }
            TransportMode::Udp => {
                let udp = self.udp.as_mut().ok_or_else(|| {
                    Error::Transport("UDP transport is not available".to_owned())
                })?;
                udp.recv().await?
            }
            TransportMode::Mqtt => {
                let mqtt = self.mqtt.as_mut().ok_or_else(|| {
                    Error::Transport("MQTT transport is not available".to_owned())
                })?;
                mqtt.next().await?
            }
        };
        self.ingest(inbound.clone())?;
        Ok(inbound)
    }

    /// Broadcast a validated raw frame (such as the discovery request) over the
    /// active UDP transport, without consuming an inbound frame.
    ///
    /// # Errors
    /// Returns a transport error when no UDP socket is attached or sending fails.
    pub async fn broadcast(&self, payload: &Value) -> Result<()> {
        match self.mode {
            TransportMode::Offline => {
                Err(Error::Transport("no transport attached".to_owned()))
            }
            TransportMode::Udp => {
                let udp = self.udp.as_ref().ok_or_else(|| {
                    Error::Transport("UDP transport is not available".to_owned())
                })?;
                udp.send(payload).await
            }
            TransportMode::Mqtt => Err(Error::Transport(
                "discovery requires UDP broadcast mode".to_owned(),
            )),
        }
    }

    /// Build a discovery request frame for LAN broadcast.
    #[must_use]
    pub fn discovery_frame() -> Value {
        serde_json::json!({ "cmd": protocol::DISCOVERY_COMMAND })
    }

    /// Convenience helper returning the downlink topic for a registered device.
    pub fn command_topic(&self, mac: &MacAddress) -> Result<String> {
        let device = self
            .devices
            .get(mac)
            .ok_or_else(|| Error::DeviceNotFound(mac.to_string()))?;
        Ok(set_topic(device.kind, mac))
    }

    fn record_history(
        history: &mut HistoryMap,
        mac: &MacAddress,
        telemetry: &BTreeMap<String, Value>,
        now: u64,
    ) {
        for field in HISTORY_FIELDS {
            let Some(value) = telemetry.get(*field).and_then(numeric_value) else {
                continue;
            };
            let series = history
                .entry((mac.clone(), (*field).to_owned()))
                .or_default();
            if series.last().is_some_and(|last| (last.value - value).abs() < f64::EPSILON) {
                continue;
            }
            series.push(TelemetryPoint {
                timestamp_secs: now,
                value,
            });
            if series.len() > MAX_HISTORY_POINTS {
                series.drain(..series.len() - MAX_HISTORY_POINTS);
            }
        }
    }
}

fn numeric_value(value: &Value) -> Option<f64> {
    match value {
        Value::Number(n) => n.as_f64(),
        Value::String(s) => s.trim().parse::<f64>().ok(),
        _ => None,
    }
}
