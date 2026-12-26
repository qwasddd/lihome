//! Transport adapters: LAN UDP broadcast and self-hosted MQTT broker.
//!
//! Both transports carry the exact same JSON frames; only the addressing
//! differs. UDP is convenient for pairing and discovery but unreliable on some
//! routers, so MQTT is recommended for steady state control.

use std::net::SocketAddr;
use std::time::Duration;

use rumqttc::{AsyncClient, Event, EventLoop, MqttOptions, Packet, QoS};
use serde_json::Value;
use tokio::net::UdpSocket;

use crate::device::{DeviceKind, MacAddress};
use crate::error::{Error, Result};
use crate::protocol::{
    self, Discovery, Frame, TOPIC_SENSOR_WILDCARD, TOPIC_UPLINK_WILDCARD, TopicKind,
    UDP_BROADCAST, UDP_COMMAND_PORT, UDP_LISTEN_PORT, MAX_FRAME_BYTES,
};

/// Default MQTT client identifier.
pub const DEFAULT_CLIENT_ID: &str = "zcontrol-core";

/// Connection settings for a self-hosted MQTT broker.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MqttConfig {
    /// Broker hostname or IP.
    pub host: String,
    /// Broker TCP port, usually 1883 (or 8883 for TLS).
    pub port: u16,
    /// Optional username.
    pub username: Option<String>,
    /// Optional password.
    pub password: Option<String>,
    /// Unique client identifier.
    pub client_id: String,
}

impl MqttConfig {
    /// Construct a config for an anonymous broker connection.
    #[must_use]
    pub fn new(host: impl Into<String>, port: u16) -> Self {
        Self {
            host: host.into(),
            port,
            username: None,
            password: None,
            client_id: DEFAULT_CLIENT_ID.to_owned(),
        }
    }

    /// Attach broker credentials.
    #[must_use]
    pub fn with_credentials(mut self, username: impl Into<String>, password: impl Into<String>) -> Self {
        self.username = Some(username.into());
        self.password = Some(password.into());
        self
    }

    /// Use a distinct client identifier (required when multiple clients share a broker).
    #[must_use]
    pub fn with_client_id(mut self, client_id: impl Into<String>) -> Self {
        self.client_id = client_id.into();
        self
    }
}

/// Any frame received from a device.
#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub enum Inbound {
    /// MQTT `state` echo.
    State(Frame),
    /// MQTT `sensor` telemetry report.
    Sensor(Frame),
    /// UDP state frame (no topic information).
    Udp(Frame),
    /// Discovery reply to `device report`.
    Discovery(Discovery),
}

impl Inbound {
    /// Source MAC of the frame.
    #[must_use]
    pub fn mac(&self) -> &MacAddress {
        match self {
            Self::State(f) | Self::Sensor(f) | Self::Udp(f) => &f.mac,
            Self::Discovery(d) => &d.mac,
        }
    }

    /// Device family of the frame.
    #[must_use]
    pub fn kind(&self) -> DeviceKind {
        match self {
            Self::State(f) | Self::Sensor(f) | Self::Udp(f) => f.kind,
            Self::Discovery(d) => d.kind,
        }
    }

    /// Underlying JSON frame, if this is not a discovery reply.
    #[must_use]
    pub fn frame(&self) -> Option<&Frame> {
        match self {
            Self::State(f) | Self::Sensor(f) | Self::Udp(f) => Some(f),
            Self::Discovery(_) => None,
        }
    }
}

/// UDP broadcast transport using port 10181 (listen) / 10182 (send).
pub struct UdpTransport {
    socket: UdpSocket,
    target: SocketAddr,
}

impl UdpTransport {
    /// Bind the standard zControl listening port on all interfaces.
    pub async fn bind() -> Result<Self> {
        Self::bind_port(UDP_LISTEN_PORT).await
    }

    /// Bind a custom local port (useful for tests or multiple app instances).
    pub async fn bind_port(port: u16) -> Result<Self> {
        let socket = UdpSocket::bind(("0.0.0.0", port))
            .await
            .map_err(|e| Error::Transport(format!("UDP bind failed: {e}")))?;
        socket
            .set_broadcast(true)
            .map_err(|e| Error::Transport(format!("UDP broadcast enable failed: {e}")))?;
        let target = SocketAddr::new(
            UDP_BROADCAST
                .parse()
                .map_err(|e| Error::Transport(format!("invalid broadcast address: {e}")))?,
            UDP_COMMAND_PORT,
        );
        Ok(Self { socket, target })
    }

    /// Actual bound local address.
    pub fn local_addr(&self) -> Result<SocketAddr> {
        self.socket
            .local_addr()
            .map_err(|e| Error::Transport(e.to_string()))
    }

    /// Broadcast one validated JSON frame to the LAN.
    pub async fn send(&self, payload: &Value) -> Result<()> {
        let bytes = serde_json::to_vec(payload)?;
        if bytes.len() > MAX_FRAME_BYTES {
            return Err(Error::RejectedCommand("UDP frame exceeds 1023 bytes".to_owned()));
        }
        self.socket
            .send_to(&bytes, self.target)
            .await
            .map_err(|e| Error::Transport(format!("UDP send failed: {e}")))?;
        Ok(())
    }

    /// Receive the next valid device frame, skipping our own discovery broadcasts.
    pub async fn recv(&self) -> Result<Inbound> {
        let mut buf = [0_u8; 2048];
        loop {
            let (len, _from) = self
                .socket
                .recv_from(&mut buf)
                .await
                .map_err(|e| Error::Transport(format!("UDP recv failed: {e}")))?;
            let raw = &buf[..len];
            if protocol::is_discovery_request(raw) {
                continue;
            }
            if let Ok(discovery) = Discovery::decode(raw) {
                return Ok(Inbound::Discovery(discovery));
            }
            let kind = infer_kind(raw).unwrap_or(DeviceKind::Ztc1);
            let frame = Frame::decode(raw, kind)?;
            return Ok(Inbound::Udp(frame));
        }
    }
}

fn infer_kind(raw: &[u8]) -> Option<DeviceKind> {
    let value: Value = serde_json::from_slice(raw).ok()?;
    let obj = value.as_object()?;
    if let Some(code) = obj.get("type_name").and_then(Value::as_str) {
        return DeviceKind::from_code(code).ok();
    }
    // zM1 sensor frames are broadcast without `type_name` or `name`; their
    // distinctive `PM25` / `formaldehyde` fields identify the hardware family.
    if obj.contains_key("PM25") || obj.contains_key("formaldehyde") {
        return Some(DeviceKind::Zm1);
    }
    let prefix = obj.get("name").and_then(Value::as_str)?.split('_').next()?;
    DeviceKind::from_code(prefix).ok()
}

/// MQTT transport wrapping a rumqttc async client and its event loop.
pub struct MqttTransport {
    client: AsyncClient,
    eventloop: EventLoop,
}

impl MqttTransport {
    /// Create an unconnected MQTT client; [`Self::next`] drives the connection.
    pub fn connect(config: &MqttConfig) -> Result<Self> {
        let mut options = MqttOptions::new(config.client_id.clone(), config.host.clone(), config.port);
        options.set_keep_alive(Duration::from_secs(30));
        if let (Some(user), Some(pass)) = (&config.username, &config.password) {
            options.set_credentials(user.clone(), pass.clone());
        }
        let (client, eventloop) = AsyncClient::new(options, 64);
        Ok(Self { client, eventloop })
    }

    /// Subscribe to `state` and `sensor` topics of all zControl devices.
    pub async fn subscribe_uplinks(&self) -> Result<()> {
        for topic in [TOPIC_UPLINK_WILDCARD, TOPIC_SENSOR_WILDCARD] {
            self.client
                .subscribe(topic, QoS::AtLeastOnce)
                .await
                .map_err(|e| Error::Transport(format!("MQTT subscribe failed: {e}")))?;
        }
        Ok(())
    }

    /// Publish one validated JSON frame to an explicit MQTT topic.
    pub async fn publish(&self, topic: &str, payload: &Value) -> Result<()> {
        let bytes = serde_json::to_vec(payload)?;
        if bytes.len() > MAX_FRAME_BYTES {
            return Err(Error::RejectedCommand("MQTT frame exceeds 1023 bytes".to_owned()));
        }
        self.client
            .publish(topic, QoS::AtLeastOnce, false, bytes)
            .await
            .map_err(|e| Error::Transport(format!("MQTT publish failed: {e}")))?;
        Ok(())
    }

    /// Drive the event loop until the next uplink frame arrives.
    pub async fn next(&mut self) -> Result<Inbound> {
        loop {
            match self.eventloop.poll().await {
                Ok(Event::Incoming(Packet::Publish(publish))) => {
                    let raw = &publish.payload;
                    if let Some((kind, _mac, topic_kind)) = protocol::parse_topic(&publish.topic) {
                        let frame = Frame::decode(raw, kind)?;
                        return Ok(match topic_kind {
                            TopicKind::State => Inbound::State(frame),
                            TopicKind::Sensor => Inbound::Sensor(frame),
                            TopicKind::Set => Inbound::Udp(frame),
                        });
                    }
                    if let Ok(discovery) = Discovery::decode(raw) {
                        return Ok(Inbound::Discovery(discovery));
                    }
                }
                Ok(_) => {}
                Err(err) => return Err(Error::Transport(format!("MQTT connection error: {err}"))),
            }
        }
    }
}
