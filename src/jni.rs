//! JNI bridge for the Android application (`com.lxg.lihome.core.RustBridge`).
//!
//! Enabled by the `jni` feature. All methods exchange UTF-8 JSON strings so the
//! Kotlin layer needs no generated struct bindings. Network operations are
//! executed on a shared Tokio runtime; Kotlin polls `nativePoll()` on a
//! coroutine to receive frames without blocking the main thread.
//!
//! The `Java_*` entry points mirror `RustBridge.kt` one-to-one and are not
//! called from Rust, so their docs live in Kotlin instead of rustdoc.

#![allow(missing_docs)]

use std::collections::BTreeMap;
#[cfg(feature = "sqlite")]
use std::sync::Arc;
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use jni::JNIEnv;
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use serde_json::{Value, json};

use crate::transport::UdpTransport;
#[cfg(feature = "sqlite")]
use crate::HistoryStore;
use crate::{
    Command, Controller, DeviceKind, HistoryQuery, HistoryRange, MacAddress, MqttConfig, Setting,
    TimerSlot, controller,
};
#[cfg(not(feature = "sqlite"))]
use crate::MemoryStore;
#[cfg(feature = "sqlite")]
use crate::SqliteStore;

#[cfg(target_os = "android")]
unsafe extern "C" {
    fn __android_log_write(
        prio: i32,
        tag: *const std::ffi::c_char,
        text: *const std::ffi::c_char,
    ) -> i32;
}

/// Route Rust panic messages into Android logcat (tag `RustPanic`), where the
/// default stderr hook is invisible, so a JNI panic can be diagnosed instead of
/// producing an opaque SIGABRT.
fn install_panic_hook() {
    static INSTALLED: OnceLock<()> = OnceLock::new();
    INSTALLED.get_or_init(|| {
        #[cfg(target_os = "android")]
        std::panic::set_hook(Box::new(|info| {
            let tag = std::ffi::CString::new("RustPanic").unwrap();
            let text = std::ffi::CString::new(format!("{info}").replace('\0', " ")).unwrap();
            unsafe {
                __android_log_write(6, tag.as_ptr(), text.as_ptr());
            }
        }));
    });
}

#[cfg(feature = "sqlite")]
struct SharedStore(Arc<Mutex<SqliteStore>>);

#[cfg(feature = "sqlite")]
impl HistoryStore for SharedStore {
    fn append(&mut self, record: &crate::HistoryRecord) -> crate::Result<()> {
        self.0.lock().map_err(poisoned)?.append(record)
    }

    fn query(
        &self,
        query: &HistoryQuery,
    ) -> crate::Result<Vec<crate::HistoryRecord>> {
        self.0.lock().map_err(poisoned)?.query(query)
    }

    fn latest(
        &self,
        mac: &MacAddress,
    ) -> crate::Result<Vec<crate::HistoryRecord>> {
        self.0.lock().map_err(poisoned)?.latest(mac)
    }

    fn prune(&mut self, before_secs: u64) -> crate::Result<usize> {
        self.0.lock().map_err(poisoned)?.prune(before_secs)
    }
}

#[cfg(feature = "sqlite")]
fn poisoned<T>(_: std::sync::PoisonError<T>) -> crate::Error {
    crate::Error::Transport("internal state lock poisoned".to_owned())
}

struct AppState {
    controller: Controller,
    #[cfg(feature = "sqlite")]
    store: Option<Arc<Mutex<SqliteStore>>>,
    #[allow(dead_code)]
    mqtt_config: Option<MqttConfig>,
}

static RUNTIME: OnceLock<Result<tokio::runtime::Runtime, String>> = OnceLock::new();
static STATE: OnceLock<Mutex<AppState>> = OnceLock::new();

fn runtime() -> Result<&'static tokio::runtime::Runtime, String> {
    install_panic_hook();
    RUNTIME
        .get_or_init(|| {
            tokio::runtime::Builder::new_multi_thread()
                .enable_all()
                .build()
                .map_err(|e| e.to_string())
        })
        .as_ref()
        .map_err(Clone::clone)
}

fn state() -> Result<std::sync::MutexGuard<'static, AppState>, String> {
    install_panic_hook();
    let guard = STATE
        .get()
        .ok_or_else(|| "nativeInit() has not been called".to_owned())?
        .lock()
        .map_err(|_| "internal state lock poisoned".to_owned())?;
    Ok(guard)
}

fn into_json(env: &mut JNIEnv, value: Value) -> jstring {
    match env.new_string(value.to_string()) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn ok_json(env: &mut JNIEnv, value: Value) -> jstring {
    into_json(env, json!({ "ok": true, "data": value }))
}

fn err_json(env: &mut JNIEnv, message: impl AsRef<str>) -> jstring {
    into_json(env, json!({ "ok": false, "error": message.as_ref() }))
}

fn read_string(env: &mut JNIEnv, input: &JString) -> Result<String, String> {
    env.get_string(input)
        .map(|s| s.into())
        .map_err(|e| e.to_string())
}

fn device_summary(telemetry: &BTreeMap<String, Value>) -> String {
    let num = |key: &str| -> Option<f64> {
        telemetry.get(key).and_then(|v| match v {
            Value::Number(n) => n.as_f64(),
            Value::String(s) => s.trim().parse::<f64>().ok(),
            _ => None,
        })
    };
    let mut parts = Vec::new();
    if let Some(power) = num("power") {
        parts.push(format!("{power:.1} W"));
    }
    if let Some(pm25) = num("pm25") {
        parts.push(format!("PM2.5 {pm25:.0}"));
    }
    if let Some(hcho) = num("hcho") {
        parts.push(format!("甲醛 {hcho:.2}"));
    }
    if let Some(temp) = num("temperature") {
        parts.push(format!("{temp:.1}°C"));
    }
    if let Some(hum) = num("humidity") {
        parts.push(format!("{hum:.0}%"));
    }
    if let Some(weight) = num("weight") {
        parts.push(format!("{weight:.1} kg"));
    }
    if let Some(fan) = num("fan") {
        parts.push(format!("风速 {fan:.0} 档"));
    }
    if parts.is_empty() {
        "在线 · 暂无遥测".to_owned()
    } else {
        parts.join(" · ")
    }
}

fn parse_command(raw: &str) -> Result<Command, String> {
    let v: Value = serde_json::from_str(raw).map_err(|e| e.to_string())?;
    let ty = v
        .get("type")
        .and_then(Value::as_str)
        .ok_or("missing command type")?;
    match ty {
        "plug" => Ok(Command::Plug {
            index: v
                .get("index")
                .and_then(Value::as_u64)
                .ok_or("missing plug index")? as u8,
            on: v
                .get("on")
                .and_then(Value::as_bool)
                .ok_or("missing plug on")?,
        }),
        "brightness" => Ok(Command::Brightness(
            v.get("level").and_then(Value::as_u64).ok_or("missing level")? as u8,
        )),
        "interval" => {
            let seconds = v
                .get("seconds")
                .and_then(Value::as_u64)
                .ok_or("missing seconds")?;
            let seconds = u16::try_from(seconds).map_err(|_| "interval out of range".to_owned())?;
            Ok(Command::Interval(seconds))
        }
        "fan" => Ok(Command::FanSpeed(
            v.get("level").and_then(Value::as_u64).ok_or("missing level")? as u8,
        )),
        "child_lock" => Ok(Command::ChildLock(
            v.get("on").and_then(Value::as_bool).ok_or("missing on")?,
        )),
        "led_lock" => Ok(Command::LedLock(
            v.get("on").and_then(Value::as_bool).ok_or("missing on")?,
        )),
        "restart" => Ok(Command::Restart),
        "query" => {
            let field = v.get("field").and_then(Value::as_str).ok_or("missing field")?;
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
                "interval",
            ];
            let field = allowed
                .into_iter()
                .find(|c| *c == field)
                .ok_or("field not on query whitelist")?;
            Ok(Command::Query(field))
        }
        "timer" => Ok(Command::Timer(TimerSlot {
            plug: v.get("plug").and_then(Value::as_u64).ok_or("missing plug")? as u8,
            index: v.get("index").and_then(Value::as_u64).ok_or("missing index")? as u8,
            hour: v.get("hour").and_then(Value::as_u64).ok_or("missing hour")? as u8,
            minute: v.get("minute").and_then(Value::as_u64).ok_or("missing minute")? as u8,
            repeat: v.get("repeat").and_then(Value::as_u64).ok_or("missing repeat")? as u8,
            action: v.get("action").and_then(Value::as_bool).ok_or("missing action")?,
            on: v.get("on").and_then(Value::as_bool).ok_or("missing on")?,
        })),
        "activate" => Ok(Command::Activate {
            code: v.get("code").and_then(Value::as_str).ok_or("missing code")?.to_owned(),
        }),
        "ota" => Ok(Command::Ota {
            url: v.get("url").and_then(Value::as_str).ok_or("missing url")?.to_owned(),
        }),
        "mqtt" => Ok(Command::Setting(Setting {
            mqtt_uri: v.get("uri").and_then(Value::as_str).map(ToOwned::to_owned),
            mqtt_port: v.get("port").and_then(Value::as_u64).map(|p| p as u16),
            mqtt_user: v.get("user").and_then(Value::as_str).map(ToOwned::to_owned),
            mqtt_password: v
                .get("password")
                .and_then(Value::as_str)
                .map(ToOwned::to_owned),
            ..Setting::default()
        })),
        other => Err(format!("unknown command type: {other}")),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    db_path: JString,
) -> jstring {
    let path = match read_string(&mut env, &db_path) {
        Ok(p) => p,
        Err(e) => return err_json(&mut env, e),
    };
    let setup = (|| -> Result<(), String> {
        let _ = runtime()?;
        let mut controller = Controller::new();

        #[cfg(feature = "sqlite")]
        {
            let mut store = SqliteStore::open(&path).map_err(|e| e.to_string())?;
            for device in store.cached_devices().map_err(|e| e.to_string())? {
                controller.register(device.mac, device.kind, Some(device.name));
            }
            // Persist canonical display names (e.g. 斐讯空气检测仪) for cached
            // devices so an App upgrade immediately replaces old `zM1_XXXX` labels.
            for device in controller.devices() {
                store.upsert_device(&device).map_err(|e| e.to_string())?;
            }
            let shared = Arc::new(Mutex::new(store));
            controller
                .attach_store(Box::new(SharedStore(shared.clone())))
                .map_err(|e| e.to_string())?;
            let _ = STATE.set(Mutex::new(AppState {
                controller,
                store: Some(shared),
                mqtt_config: None,
            }));
        }
        #[cfg(not(feature = "sqlite"))]
        {
            let _ = path;
            controller
                .attach_store(Box::new(MemoryStore::new()))
                .map_err(|e| e.to_string())?;
            let _ = STATE.set(Mutex::new(AppState {
                controller,
                mqtt_config: None,
            }));
        }
        Ok(())
    })();

    match setup {
        Ok(()) => ok_json(&mut env, json!({ "mode": "ready" })),
        Err(e) => err_json(&mut env, e),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeDiscover(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    install_panic_hook();
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let run = || -> Result<Value, String> {
            let rt = runtime()?;
            // Reuse the controller's UDP socket: nativePoll() binds port 10181 as
            // soon as the app starts, so binding a second socket here would fail
            // with EADDRINUSE (or compete with poll for discovery replies).
            let mut app = state()?;
            if app.controller.mode() == crate::TransportMode::Offline {
                let udp = rt
                    .block_on(UdpTransport::bind())
                    .map_err(|e| e.to_string())?;
                rt.block_on(app.controller.set_udp(udp));
            }
            let frame = Controller::discovery_frame();
            rt.block_on(app.controller.broadcast(&frame))
                .map_err(|e| e.to_string())?;
            let mut found = Vec::new();
            let start = std::time::Instant::now();
            let deadline = start + Duration::from_secs(5);
            let mut rebroadcast_at = start + Duration::from_millis(1500);
            loop {
                let remaining = deadline.saturating_duration_since(std::time::Instant::now());
                if remaining.is_zero() {
                    break;
                }
                if found.is_empty() && std::time::Instant::now() >= rebroadcast_at {
                    let _ = rt.block_on(app.controller.broadcast(&frame));
                    rebroadcast_at += Duration::from_millis(1500);
                }
                match rt.block_on(async {
                    tokio::time::timeout(remaining, app.controller.next_inbound()).await
                }) {
                    Ok(Ok(crate::Inbound::Discovery(d))) => {
                        let entry = json!({
                            "mac": d.mac.as_str(), "kind": d.kind.code(),
                            "name": d.name, "ip": d.ip
                        });
                        // next_inbound() already registered the device and updated
                        // its online/IP state on the controller.
                        #[cfg(feature = "sqlite")]
                        if let Some(store) = &app.store {
                            let device = app.controller.device(&d.mac).cloned();
                            if let Some(device) = device {
                                let _ = store
                                    .lock()
                                    .map_err(poisoned)
                                    .and_then(|mut s| s.upsert_device(&device))
                                    .map_err(|e| e.to_string());
                            }
                        }
                        if !found.contains(&entry) {
                            found.push(entry);
                        }
                    }
                    _ => {}
                }
            }
            Ok(json!(found))
        };
        match run() {
            Ok(v) => ok_json(&mut env, v),
            Err(e) => err_json(&mut env, e),
        }
    }));
    result.unwrap_or_else(|_| err_json(&mut env, "nativeDiscover panicked; see RustPanic logcat"))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeDevices(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let run = || -> Result<Value, String> {
        let app = state()?;
        let list: Vec<Value> = app
            .controller
            .devices()
            .into_iter()
            .map(|d| {
                let summary = device_summary(&d.telemetry);
                json!({
                    "mac": d.mac.as_str(),
                    "kind": d.kind.code(),
                    "name": d.name,
                    "ip": d.ip,
                    "firmware": d.firmware,
                    "online": d.online,
                    "summary": summary,
                    "telemetry": d.telemetry,
                })
            })
            .collect();
        Ok(json!(list))
    };
    match run() {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

fn dispatch_command(env: &mut JNIEnv, mac: JString, command: Command) -> Result<Value, String> {
    install_panic_hook();
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        dispatch_command_inner(env, mac, command)
    }))
    .unwrap_or_else(|_| Err("command panicked; see RustPanic logcat".to_owned()))
}

fn dispatch_command_inner(env: &mut JNIEnv, mac: JString, command: Command) -> Result<Value, String> {
    let mac = MacAddress::parse(&read_string(env, &mac)?).map_err(|e| e.to_string())?;
    let rt = runtime()?;
    let mut app = state()?;
    if app.controller.device(&mac).is_none() {
        app.controller.register(mac.clone(), DeviceKind::Ztc1, None);
    }
    if app.controller.mode() == crate::TransportMode::Offline {
        let udp = rt
            .block_on(UdpTransport::bind())
            .map_err(|e| e.to_string())?;
        rt.block_on(app.controller.set_udp(udp));
    }
    rt.block_on(app.controller.command(&mac, command))
        .map_err(|e| e.to_string())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeCommand(
    mut env: JNIEnv,
    _class: JClass,
    mac: JString,
    command_json: JString,
) -> jstring {
    let parsed = read_string(&mut env, &command_json).and_then(|raw| parse_command(&raw));
    match parsed.and_then(|command| dispatch_command(&mut env, mac, command)) {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeActivate(
    mut env: JNIEnv,
    _class: JClass,
    mac: JString,
    code: JString,
) -> jstring {
    let parsed = read_string(&mut env, &code).and_then(|code| {
        crate::ActivationFlow::new()
            .activate(&code)
            .map_err(|e| e.to_string())
    });
    match parsed.and_then(|command| dispatch_command(&mut env, mac, command)) {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeOta(
    mut env: JNIEnv,
    _class: JClass,
    mac: JString,
    url: JString,
) -> jstring {
    let parsed = read_string(&mut env, &url).and_then(|url| {
        crate::OtaFlow::new()
            .start(&url)
            .map_err(|e| e.to_string())
    });
    match parsed.and_then(|command| dispatch_command(&mut env, mac, command)) {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
    mac: JString,
) -> jstring {
    match dispatch_command(&mut env, mac, Command::Query("version")) {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeLock(
    mut env: JNIEnv,
    _class: JClass,
    mac: JString,
) -> jstring {
    match dispatch_command(&mut env, mac, Command::Query("lock")) {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeProvisionGuide(
    mut env: JNIEnv,
    _class: JClass,
    kind: JString,
) -> jstring {
    let mut run = || -> Result<Value, String> {
        let code = read_string(&mut env, &kind)?;
        let guide = if code.trim().is_empty() {
            crate::guide_all().to_vec()
        } else {
            crate::guide_for_code(&code).map_err(|e| e.to_string())?
        };
        Ok(json!(guide))
    };
    match run() {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

/// Delete history samples older than `before_secs` (Unix seconds). Pass
/// `i64::MAX` to clear all stored history.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativePruneHistory(
    mut env: JNIEnv,
    _class: JClass,
    before_secs: jni::sys::jlong,
) -> jstring {
    #[cfg(feature = "sqlite")]
    {
        let run = || -> Result<Value, String> {
            let app = state()?;
            let store = app
                .store
                .as_ref()
                .ok_or_else(|| "history store unavailable".to_owned())?;
            let cutoff = u64::try_from(before_secs).unwrap_or(0);
            let deleted = store
                .lock()
                .map_err(poisoned)
                .map_err(|e| e.to_string())?
                .prune(cutoff)
                .map_err(|e| e.to_string())?;
            Ok(json!({ "deleted": deleted }))
        };
        match run() {
            Ok(v) => ok_json(&mut env, v),
            Err(e) => err_json(&mut env, e),
        }
    }
    #[cfg(not(feature = "sqlite"))]
    {
        let _ = before_secs;
        err_json(&mut env, "history store unavailable")
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeHistory(
    mut env: JNIEnv,
    _class: JClass,
    mac: JString,
    field: JString,
    range: JString,
) -> jstring {
    let mut run = || -> Result<Value, String> {
        let mac = MacAddress::parse(&read_string(&mut env, &mac)?).map_err(|e| e.to_string())?;
        let field = read_string(&mut env, &field)?;
        let range = read_string(&mut env, &range)?;
        let range = HistoryRange::from_code(&range).ok_or("unknown history range")?;
        let app = state()?;
        let query = HistoryQuery::new(mac, field, range, controller::now_secs());
        let rows = app
            .controller
            .history_from_store(&query)
            .map_err(|e| e.to_string())?;
        let points: Vec<Value> = rows
            .into_iter()
            .map(|r| {
                json!({
                    "t": r.timestamp_secs, "v": r.value, "source": r.source
                })
            })
            .collect();
        Ok(json!(points))
    };
    match run() {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativeSetMqtt(
    mut env: JNIEnv,
    _class: JClass,
    uri: JString,
    port: jni::sys::jint,
    user: JString,
    password: JString,
) -> jstring {
    let mut run = || -> Result<Value, String> {
        let uri = read_string(&mut env, &uri)?;
        let user = read_string(&mut env, &user)?;
        let password = read_string(&mut env, &password)?;
        if uri.trim().is_empty() || uri.contains('@') {
            return Err("invalid mqtt_uri".to_owned());
        }
        let mut cfg = MqttConfig::new(uri, port as u16);
        if !user.is_empty() {
            cfg = cfg.with_credentials(user, password);
        }
        let rt = runtime()?;
        let mut app = state()?;
        rt.block_on(app.controller.set_mqtt(&cfg))
            .map_err(|e| e.to_string())?;
        app.mqtt_config = Some(cfg);
        Ok(json!({ "transport": "mqtt", "connected": true }))
    };
    match run() {
        Ok(v) => ok_json(&mut env, v),
        Err(e) => err_json(&mut env, e),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_lxg_lihome_core_RustBridge_nativePoll(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    install_panic_hook();
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let run = || -> Result<Value, String> {
            let rt = runtime()?;
            let mut app = state()?;
            if app.controller.mode() == crate::TransportMode::Offline {
                let udp = rt
                    .block_on(UdpTransport::bind())
                    .map_err(|e| e.to_string())?;
                rt.block_on(app.controller.set_udp(udp));
            }
            match rt.block_on(async {
                tokio::time::timeout(Duration::from_millis(900), app.controller.next_inbound()).await
            }) {
                Ok(Ok(inbound)) => {
                    let kind = app
                        .controller
                        .device(inbound.mac())
                        .map_or(inbound.kind().code(), |d| d.kind.code());
                    Ok(json!({
                    "mac": inbound.mac().as_str(),
                    "kind": kind,
                    "type": match inbound {
                        crate::Inbound::State(_) => "state",
                        crate::Inbound::Sensor(_) => "sensor",
                        crate::Inbound::Udp(_) => "udp",
                        crate::Inbound::Discovery(_) => "discovery",
                    },
                    "payload": inbound.frame().map(|f| &f.payload),
                    }))
                }
                Ok(Err(e)) => Err(e.to_string()),
                Err(_) => Ok(Value::Null),
            }
        };
        match run() {
            Ok(v) => ok_json(&mut env, v),
            Err(e) => err_json(&mut env, e),
        }
    }));
    result.unwrap_or_else(|_| err_json(&mut env, "nativePoll panicked; see RustPanic logcat"))
}
