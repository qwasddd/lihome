//! Command-line companion for the zControl Rust core.

use std::collections::BTreeSet;
use std::time::Duration;

use clap::{Parser, Subcommand};
use zcontrol_core::{
    Command, Controller, DeviceKind, HistoryQuery, HistoryRange, HistoryStore, Inbound, MacAddress,
    Setting, UdpTransport,
};
#[cfg(feature = "sqlite")]
use zcontrol_core::SqliteStore;
#[cfg(not(feature = "sqlite"))]
use zcontrol_core::MemoryStore;

#[derive(Parser)]
#[command(name = "zcontrol-cli", version, about = "zControl protocol core CLI")]
struct Cli {
    /// SQLite history database path.
    #[arg(long, global = true, default_value = "zcontrol.db")]
    db: String,
    /// Local UDP listening port (devices broadcast replies to 10181).
    #[arg(long, global = true, default_value_t = 10181)]
    udp_port: u16,
    #[command(subcommand)]
    action: Action,
}

#[derive(Subcommand)]
enum Action {
    /// Broadcast a discovery request and print answering devices.
    Discover {
        /// Seconds to listen for replies.
        #[arg(long, default_value_t = 4)]
        seconds: u64,
    },
    /// List devices cached in the SQLite database.
    Devices,
    /// Toggle one socket on a power strip.
    Set {
        /// Target device MAC.
        mac: String,
        /// Zero-based plug index (plug_0 .. plug_5).
        plug: u8,
        /// Desired state.
        #[arg(value_parser = ["on", "off"])]
        state: String,
        /// Device family code, e.g. zTC1, zDC1, zMOPS.
        #[arg(long, default_value = "zTC1")]
        kind: String,
    },
    /// Query a whitelisted field by sending null.
    Query {
        mac: String,
        field: String,
        #[arg(long, default_value = "zTC1")]
        kind: String,
    },
    /// Sync MQTT broker settings to a device (the App's cloud icon).
    MqttSync {
        mac: String,
        #[arg(long)]
        uri: String,
        #[arg(long, default_value_t = 1883)]
        port: u16,
        #[arg(long, default_value = "")]
        user: String,
        #[arg(long, default_value = "")]
        password: String,
        #[arg(long, default_value = "zTC1")]
        kind: String,
    },
    /// Submit an activation code (`lock`) to zTC1 v0.10.3+.
    Activate {
        mac: String,
        code: String,
        #[arg(long, default_value = "zTC1")]
        kind: String,
    },
    /// Start an OTA upgrade from a direct firmware URL (`setting.ota`).
    Ota {
        mac: String,
        url: String,
        #[arg(long, default_value = "zTC1")]
        kind: String,
    },
    /// Query the current firmware version.
    Version {
        mac: String,
        #[arg(long, default_value = "zTC1")]
        kind: String,
    },
    /// Query the activation status (`lock`).
    Lock {
        mac: String,
        #[arg(long, default_value = "zTC1")]
        kind: String,
    },
    /// Print the step-by-step Wi-Fi provisioning guide.
    ProvisionGuide,
    /// Print persisted telemetry samples for one device/field.
    History {
        mac: String,
        field: String,
        #[arg(long, default_value = "24h")]
        range: String,
    },
    /// Keep listening on UDP, print frames and archive telemetry to SQLite.
    Serve,
}

fn open_store(path: &str) -> zcontrol_core::Result<Box<dyn HistoryStore>> {
    #[cfg(feature = "sqlite")]
    {
        Ok(Box::new(SqliteStore::open(path)?))
    }
    #[cfg(not(feature = "sqlite"))]
    {
        let _ = path;
        Ok(Box::new(MemoryStore::new()))
    }
}

fn print_json<T: serde::Serialize>(value: &T) -> zcontrol_core::Result<()> {
    println!("{}", serde_json::to_string_pretty(value)?);
    Ok(())
}

fn parse_mac(raw: &str) -> zcontrol_core::Result<MacAddress> {
    MacAddress::parse(raw)
}

fn parse_kind(raw: &str) -> zcontrol_core::Result<DeviceKind> {
    DeviceKind::from_code(raw)
}

#[tokio::main]
async fn main() -> zcontrol_core::Result<()> {
    let cli = Cli::parse();
    match cli.action {
        Action::Discover { seconds } => discover(cli.udp_port, seconds).await,
        Action::Devices => devices(&cli.db),
        Action::Set {
            mac,
            plug,
            state,
            kind,
        } => {
            let command = Command::Plug {
                index: plug,
                on: state == "on",
            };
            send_udp(cli.udp_port, parse_mac(&mac)?, parse_kind(&kind)?, command).await
        }
        Action::Query { mac, field, kind } => {
            let allowed = [
                "power",
                "total_time",
                "ssid",
                "version",
                "lock",
                "name",
                "child_lock",
                "led_lock",
                "power_calibration",
            ];
            let field = allowed
                .into_iter()
                .find(|candidate| *candidate == field)
                .ok_or_else(|| {
                    zcontrol_core::Error::RejectedCommand(format!("field {field:?} is not queryable"))
                })?;
            send_udp(cli.udp_port, parse_mac(&mac)?, parse_kind(&kind)?, Command::Query(field))
                .await
        }
        Action::MqttSync {
            mac,
            uri,
            port,
            user,
            password,
            kind,
        } => {
            let setting = Setting {
                mqtt_uri: Some(uri),
                mqtt_port: Some(port),
                mqtt_user: (!user.is_empty()).then_some(user),
                mqtt_password: (!password.is_empty()).then_some(password),
                ..Setting::default()
            };
            send_udp(
                cli.udp_port,
                parse_mac(&mac)?,
                parse_kind(&kind)?,
                Command::Setting(setting),
            )
            .await
        }
        Action::Activate { mac, code, kind } => send_udp(
            cli.udp_port,
            parse_mac(&mac)?,
            parse_kind(&kind)?,
            Command::Activate { code },
        )
        .await,
        Action::Ota { mac, url, kind } => send_udp(
            cli.udp_port,
            parse_mac(&mac)?,
            parse_kind(&kind)?,
            Command::Ota { url },
        )
        .await,
        Action::Version { mac, kind } => send_udp(
            cli.udp_port,
            parse_mac(&mac)?,
            parse_kind(&kind)?,
            Command::Query("version"),
        )
        .await,
        Action::Lock { mac, kind } => send_udp(
            cli.udp_port,
            parse_mac(&mac)?,
            parse_kind(&kind)?,
            Command::Query("lock"),
        )
        .await,
        Action::ProvisionGuide => print_json(&zcontrol_core::guide_all()),
        Action::History { mac, field, range } => {
            let range = HistoryRange::from_code(&range).ok_or_else(|| {
                zcontrol_core::Error::RejectedCommand(format!("unknown range {range:?}"))
            })?;
            let store = open_store(&cli.db)?;
            let query = HistoryQuery::new(
                parse_mac(&mac)?,
                field,
                range,
                zcontrol_core::controller::now_secs(),
            );
            print_json(&store.query(&query)?)
        }
        Action::Serve => serve(cli.udp_port, &cli.db).await,
    }
}

async fn discover(port: u16, seconds: u64) -> zcontrol_core::Result<()> {
    let udp = UdpTransport::bind_port(port).await?;
    udp.send(&Controller::discovery_frame()).await?;
    eprintln!("broadcast discovery on port {port}, listening {seconds}s ...");
    let deadline = tokio::time::Instant::now() + Duration::from_secs(seconds);
    let mut seen = BTreeSet::new();
    loop {
        let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
        if remaining.is_zero() {
            break;
        }
        match tokio::time::timeout(remaining, udp.recv()).await {
            Ok(Ok(Inbound::Discovery(d))) => {
                if seen.insert(d.mac.clone()) {
                    print_json(&d)?;
                }
            }
            Ok(Ok(_)) => {}
            Ok(Err(err)) => eprintln!("skip invalid frame: {err}"),
            Err(_) => break,
        }
    }
    Ok(())
}

fn devices(db: &str) -> zcontrol_core::Result<()> {
    #[cfg(feature = "sqlite")]
    {
        let store = SqliteStore::open(db)?;
        print_json(&store.cached_devices()?)
    }
    #[cfg(not(feature = "sqlite"))]
    {
        let _ = db;
        println!("[] // rebuild with --features sqlite to enable device cache");
        Ok(())
    }
}

async fn send_udp(
    port: u16,
    mac: MacAddress,
    kind: DeviceKind,
    command: Command,
) -> zcontrol_core::Result<()> {
    let mut ctrl = Controller::new();
    ctrl.register(mac.clone(), kind, None);
    let (topic, frame) = ctrl.pending_command(&mac, command)?;
    let udp = UdpTransport::bind_port(port).await?;
    udp.send(&frame).await?;
    eprintln!("sent via UDP broadcast to 255.255.255.255:10182 (MQTT topic: {topic})");
    print_json(&frame)
}

async fn serve(port: u16, db: &str) -> zcontrol_core::Result<()> {
    let mut ctrl = Controller::new();
    ctrl.attach_store(open_store(db)?)?;
    let udp = UdpTransport::bind_port(port).await?;
    ctrl.set_udp(udp).await;
    eprintln!("listening on UDP port {port}; telemetry archived to {db}");
    loop {
        match ctrl.next_inbound().await {
            Ok(inbound) => {
                print_json(&inbound)?;
            }
            Err(err) => eprintln!("frame error: {err}"),
        }
    }
}
