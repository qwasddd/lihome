//! Provisioning, activation and OTA upgrade flows.
//!
//! Derived from the zTC1 Wiki ("开始使用" / "通信协议"):
//!
//! - Wi-Fi provisioning happens in the device's own AP portal at
//!   `192.168.0.1` (2.4 GHz only); the app guides the user and then rediscovers
//!   the device over UDP.
//! - Unactivated zTC1 units refuse all six socket switches, while Wi-Fi,
//!   version queries, MQTT and OTA still work. Activation sends `lock`.
//! - OTA queries `version`, sends `setting.ota` with a direct `.bin` URL (no
//!   `@`, no redirect) and tracks `ota_progress` up to 100, after which the
//!   device reboots on its own.

use serde::Serialize;
use serde_json::Value;

use crate::device::DeviceKind;
use crate::error::{Error, Result};
use crate::protocol::{self, Command, validate_activation_code, validate_ota_url};

/// Device AP portal address shown during provisioning.
pub const PORTAL_URL: &str = "http://192.168.0.1";
/// Prefix of the device's AP hotspot SSID (`zTC1_XXXX`).
pub const AP_PREFIX: &str = "zTC1_";
/// Seconds to hold the button after power-off to enter AP mode.
pub const AP_MODE_POWER_OFF_SECS: u64 = 30;
/// Seconds of long-press that resets the device to factory defaults.
pub const FACTORY_RESET_HOLD_SECS: u64 = 20;
/// Progress value reported when the firmware finishes and reboots.
pub const OTA_COMPLETE_PROGRESS: u8 = 100;

/// Ordered steps of the manual Wi-Fi provisioning flow.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
pub enum ProvisionStep {
    /// Cut power, wait for full discharge, hold the button while powering on.
    EnterApMode,
    /// Join the `zTC1_XXXX` hotspot (LED blinks slowly, 0.5 s on/off).
    ConnectHotspot,
    /// Open `192.168.0.1` in a browser.
    OpenPortal,
    /// Enter a 2.4 GHz SSID and password, then confirm "配置成功".
    SubmitWifi,
    /// Verify the device joined the router and run `device report` discovery.
    VerifyDiscovery,
    /// Activate with the personal activation code.
    Activate,
    /// Extra model-specific compatibility note.
    Note,
}

/// User-facing instruction for one provisioning step.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
pub struct ProvisionGuide {
    /// Step identifier.
    pub step: ProvisionStep,
    /// Short title.
    pub title: &'static str,
    /// Detailed instruction.
    pub detail: &'static str,
}

/// zTC1 ordered provisioning guide (kept as the default / legacy guide).
const ZTC1_GUIDE: [ProvisionGuide; 6] = [
    ProvisionGuide {
        step: ProvisionStep::EnterApMode,
        title: "1. 进入配网模式",
        detail: "排插断电约 30 秒完全放电，按住按键上电，约 5 秒后松开按键，LED 慢闪（0.5 秒亮灭）即进入配网。注意：按住超过 20 秒会恢复出厂设置。",
    },
    ProvisionGuide {
        step: ProvisionStep::ConnectHotspot,
        title: "2. 连接设备热点",
        detail: "手机连接排插热点 zTC1_XXXX（XXXX 为 MAC 后四位）。",
    },
    ProvisionGuide {
        step: ProvisionStep::OpenPortal,
        title: "3. 打开配置页面",
        detail: "浏览器访问 http://192.168.0.1，进入配网网页。",
    },
    ProvisionGuide {
        step: ProvisionStep::SubmitWifi,
        title: "4. 填写 2.4G Wi-Fi",
        detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交，提示「配置成功」。LED 快闪表示正在连接，熄灭表示连接成功。",
    },
    ProvisionGuide {
        step: ProvisionStep::VerifyDiscovery,
        title: "5. 局域网发现",
        detail: "在路由器管理页确认设备已上线，然后回到 App 点击「扫描设备」发送 device report。",
    },
    ProvisionGuide {
        step: ProvisionStep::Activate,
        title: "6. 激活设备",
        detail: "未激活时 6 个插口无法开启；Wi-Fi、版本号、MQTT 与 OTA 不受影响。输入作者自助获取的激活码提交。",
    },
];

/// Legacy full guide (zTC1), kept for the CLI and older callers.
#[must_use]
pub const fn guide_all() -> [ProvisionGuide; 6] {
    ZTC1_GUIDE
}

/// Ordered provisioning guide for one hardware family.
///
/// Steps are ported from the original SmartControl Android client
/// (`*_activity_link.xml`); models that never had a pairing page there
/// (zRGBW, ButtonMate) get a generic hotspot guide, and S3 (ESPHome) gets a
/// dedicated one.
#[must_use]
pub fn guide_for(kind: DeviceKind) -> Vec<ProvisionGuide> {
    match kind {
        DeviceKind::Ztc1 => ZTC1_GUIDE.to_vec(),
        DeviceKind::Zdc1 => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 进入配网模式",
                detail: "排插断电约 30 秒，按住按键上电，约 5 秒后松开按键（Wi-Fi 指示灯 0.5 秒慢闪）。首次配对会自动进入此模式，无需此操作。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 连接设备热点",
                detail: "手机连接排插热点 zDC1_XXXX（XXXX 为 MAC 后四位）。",
            },
            ProvisionGuide {
                step: ProvisionStep::OpenPortal,
                title: "3. 打开配置页面",
                detail: "浏览器访问 http://192.168.0.1，进入配网网页。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "4. 填写 2.4G Wi-Fi",
                detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交，提示「配置成功」。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "5. 局域网发现",
                detail: "在路由器管理页确认排插已上线（名称 zDC1_XXXX），回到 App 点击「扫描设备」。",
            },
            ProvisionGuide {
                step: ProvisionStep::Note,
                title: "6. 旧固件说明",
                detail: "v1.3.0 以下固件仅支持 SmartConfig 配对，建议先升级到 v1.3.0 及以上版本。",
            },
        ],
        DeviceKind::Za1 => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 进入配网模式",
                detail: "长按 Wi-Fi 按键约 3 秒，指示灯全部蓝色点亮（亮 1 秒后熄灭或保持常亮）即进入热点模式；首次刷机后热点可能自动打开。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 连接设备热点",
                detail: "手机连接设备热点 zA1_XXXX（XXXX 为设备唯一标识）。",
            },
            ProvisionGuide {
                step: ProvisionStep::OpenPortal,
                title: "3. 打开配置页面",
                detail: "用浏览器打开 http://192.168.0.1。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "4. 填写 2.4G Wi-Fi",
                detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交（务必填写正确）；激活码可此时填写，也可连上后在 App 设备详情里填写。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "5. 局域网发现",
                detail: "在路由器管理页确认设备已上线（名称 zA1_XXXX），回到 App 点击「扫描设备」。",
            },
            ProvisionGuide {
                step: ProvisionStep::Activate,
                title: "6. 激活设备",
                detail: "若配网时未填写激活码，可在设备详情页「激活与固件」中提交作者自助获取的激活码。",
            },
        ],
        DeviceKind::Zm1 => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 进入配网模式",
                detail: "长按侧面按键约 15 秒，直到屏幕全部点亮后松开（第一次配网无需此操作）。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 连接设备热点",
                detail: "手机连接设备热点 zM1_XXXX（XXXX 为 MAC 后四位）。",
            },
            ProvisionGuide {
                step: ProvisionStep::OpenPortal,
                title: "3. 打开配置页面",
                detail: "用浏览器打开 http://192.168.0.1。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "4. 填写 2.4G Wi-Fi",
                detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交，提示「配置成功」。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "5. 局域网发现",
                detail: "在路由器管理页确认设备已上线（名称 zM1_XXXX），回到 App 点击「扫描设备」。",
            },
            ProvisionGuide {
                step: ProvisionStep::Activate,
                title: "6. 开始使用",
                detail: "zM1 无需激活码，扫描添加后即可查看 PM2.5、甲醛、温度与湿度。",
            },
        ],
        DeviceKind::Zs7 => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 进入配网模式",
                detail: "长按复位按键约 5 秒后松开，屏幕显示上下箭头即进入配网模式。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 连接设备热点",
                detail: "手机连接设备热点 zS7_XXXX（XXXX 为 MAC 后四位）。",
            },
            ProvisionGuide {
                step: ProvisionStep::OpenPortal,
                title: "3. 打开配置页面",
                detail: "用浏览器打开 http://192.168.0.1。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "4. 填写 2.4G Wi-Fi",
                detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交，提示「配置成功」。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "5. 局域网发现",
                detail: "在路由器管理页确认设备已上线（名称 zS7_XXXX），回到 App 点击「扫描设备」。",
            },
            ProvisionGuide {
                step: ProvisionStep::Note,
                title: "6. 功能说明",
                detail: "zS7 仅支持体重数据，不支持体脂等其他指标。",
            },
        ],
        DeviceKind::Zclock => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 进入配网模式",
                detail: "设备断电，按住按键上电，约 3 秒后松开按键（Wi-Fi 模组指示灯 0.5 秒慢闪）。首次配对会自动进入此模式，无需此操作。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 连接设备热点",
                detail: "手机连接设备热点 zClock_XXXX（XXXX 为 MAC 后四位）。",
            },
            ProvisionGuide {
                step: ProvisionStep::OpenPortal,
                title: "3. 打开配置页面",
                detail: "用浏览器打开 http://192.168.0.1。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "4. 填写 2.4G Wi-Fi",
                detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交，提示「配置成功」。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "5. 局域网发现",
                detail: "在路由器管理页确认设备已上线（名称 zClock_XXXX），回到 App 点击「扫描设备」。",
            },
            ProvisionGuide {
                step: ProvisionStep::Note,
                title: "6. 提示",
                detail: "若设备已被其他网络占用，请先按固件说明恢复配网模式后重试。",
            },
        ],
        DeviceKind::Zmops => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 进入配网模式",
                detail: "插座断电约 30 秒，按住按键上电约 5 秒后松开，指示灯慢闪即进入配网模式。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 连接设备热点",
                detail: "手机连接插座热点 zMOPS_XXXX（热点名称以设备实际标签为准）。",
            },
            ProvisionGuide {
                step: ProvisionStep::OpenPortal,
                title: "3. 打开配置页面",
                detail: "用浏览器打开 http://192.168.0.1。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "4. 填写 2.4G Wi-Fi",
                detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交，提示「配置成功」。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "5. 局域网发现",
                detail: "在路由器管理页确认插座已上线，回到 App 点击「扫描设备」。",
            },
            ProvisionGuide {
                step: ProvisionStep::Note,
                title: "6. 提示",
                detail: "zMOPS 固件版本差异较大，若热点名称或按键时长与说明不符，请以设备实际标签与固件文档为准。",
            },
        ],
        DeviceKind::Zrgbw => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 确认固件",
                detail: "确认灯泡已刷入 zControl 固件，并处于首次配网或已恢复配网的状态。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 连接设备热点",
                detail: "将手机连接到灯泡发出的热点（名称以固件说明为准，通常为 zRGBW_XXXX）。",
            },
            ProvisionGuide {
                step: ProvisionStep::OpenPortal,
                title: "3. 打开配置页面",
                detail: "用浏览器打开 http://192.168.0.1。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "4. 填写 2.4G Wi-Fi",
                detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交，等待灯泡重新点亮即表示已连上路由器。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "5. 局域网发现",
                detail: "确认手机与灯泡在同一 2.4 GHz Wi-Fi，回到 App 点击「扫描设备」。",
            },
            ProvisionGuide {
                step: ProvisionStep::Note,
                title: "6. 提示",
                detail: "原版客户端没有 RGBW 灯的独立配对页，以上为通用配网流程，具体以所用固件文档为准。",
            },
        ],
        DeviceKind::ButtonMate => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 确认固件",
                detail: "确认按键伴侣已刷入 zControl 固件并上电。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 进入配网模式并连接热点",
                detail: "首次使用按固件说明进入配网模式（通常为长按按键），手机连接设备发出的热点（名称以固件说明为准）。",
            },
            ProvisionGuide {
                step: ProvisionStep::OpenPortal,
                title: "3. 打开配置页面",
                detail: "用浏览器打开 http://192.168.0.1。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "4. 填写 2.4G Wi-Fi",
                detail: "输入 2.4 GHz Wi-Fi 名称与密码并提交，等待设备重启并连入路由器。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "5. 局域网发现",
                detail: "确认手机与设备在同一 2.4 GHz Wi-Fi，回到 App 点击「扫描设备」。",
            },
            ProvisionGuide {
                step: ProvisionStep::Note,
                title: "6. 提示",
                detail: "按键伴侣为 DIY 设备，按键时长与热点名称以对应固件文档为准。",
            },
        ],
        DeviceKind::S3 => vec![
            ProvisionGuide {
                step: ProvisionStep::EnterApMode,
                title: "1. 刷入 ESPHome 固件",
                detail: "S3 排插需刷入 ESPHome 固件（见项目 esphome/s3-zcontrol.yaml），并在配置中填写 2.4 GHz Wi-Fi 名称与密码。",
            },
            ProvisionGuide {
                step: ProvisionStep::ConnectHotspot,
                title: "2. 首次配网",
                detail: "手机连接设备发出的 ESPHome 热点（名称以固件配置为准），浏览器打开 http://192.168.4.1 填写 Wi-Fi。",
            },
            ProvisionGuide {
                step: ProvisionStep::SubmitWifi,
                title: "3. 等待上线",
                detail: "等待设备重启并连入与手机相同的 2.4 GHz Wi-Fi；ESPHome 固件同时支持 Home Assistant 原生接入与离家 App 的 UDP 通道（10181/10182）。",
            },
            ProvisionGuide {
                step: ProvisionStep::VerifyDiscovery,
                title: "4. 局域网发现",
                detail: "回到 App 点击「扫描设备」，发现「S3 智能排插」后即可控制插口并查看用电与安全数据。",
            },
            ProvisionGuide {
                step: ProvisionStep::Activate,
                title: "5. 开始使用",
                detail: "S3 无需激活码，添加后即可直接使用。",
            },
            ProvisionGuide {
                step: ProvisionStep::Note,
                title: "6. 提示",
                detail: "若扫描不到，请确认路由器未开启 AP 隔离，且手机与排插在同一 2.4 GHz Wi-Fi。",
            },
        ],
    }
}

/// Parse a protocol code (e.g. `zM1`, `S3`) and return its provisioning guide.
pub fn guide_for_code(code: &str) -> Result<Vec<ProvisionGuide>> {
    let kind = DeviceKind::from_code(code.trim())?;
    Ok(guide_for(kind))
}

/// Basic sanity check for Wi-Fi credentials typed into the portal guidance UI.
pub fn validate_wifi(ssid: &str, password: &str) -> Result<()> {
    if ssid.trim().is_empty() || ssid.len() > 32 || ssid.chars().any(char::is_control) {
        return Err(Error::RejectedCommand(
            "Wi-Fi SSID must be 1..=32 characters".to_owned(),
        ));
    }
    if password.len() > 63 || password.chars().any(char::is_control) {
        return Err(Error::RejectedCommand(
            "Wi-Fi password must be at most 63 characters".to_owned(),
        ));
    }
    Ok(())
}

/// Activation state machine driven by `lock` field reports.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ActivationState {
    /// No `lock` report observed yet.
    Unknown,
    /// `{"mac":..., "lock":null}` has been sent.
    Checking,
    /// Device reports not activated.
    Inactive,
    /// Device reports `"lock": true`.
    Active,
    /// Activation code has been sent, awaiting confirmation.
    Submitting {
        /// Code currently being verified by the device.
        code: String,
    },
    /// Last activation attempt failed.
    Failed(String),
}

/// Tracks activation status and builds the corresponding commands.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ActivationFlow {
    /// Current state.
    pub state: ActivationState,
}

impl Default for ActivationFlow {
    fn default() -> Self {
        Self::new()
    }
}

impl ActivationFlow {
    /// Start in the unknown state.
    #[must_use]
    pub const fn new() -> Self {
        Self {
            state: ActivationState::Unknown,
        }
    }

    /// Build a `{"mac":..., "lock":null}` query command.
    pub fn query(&mut self) -> Command {
        self.state = ActivationState::Checking;
        Command::Query("lock")
    }

    /// Interpret a `lock` value from a state frame.
    pub fn on_lock_value(&mut self, value: &Value) -> Result<bool> {
        let active = match value {
            Value::Bool(b) => *b,
            Value::String(s) if s.eq_ignore_ascii_case("true") => true,
            Value::Number(n) if n.as_i64() == Some(1) => true,
            Value::Number(n) if n.as_i64() == Some(0) || n.as_u64() == Some(0) => false,
            Value::Null => false,
            _ => {
                self.state = ActivationState::Failed("unexpected lock field".to_owned());
                return Err(Error::RejectedCommand("unexpected lock field".to_owned()));
            }
        };
        self.state = if active {
            ActivationState::Active
        } else {
            ActivationState::Inactive
        };
        Ok(active)
    }

    /// Build a `lock` command carrying the activation code.
    pub fn activate(&mut self, code: &str) -> Result<Command> {
        validate_activation_code(code)?;
        self.state = ActivationState::Submitting {
            code: code.to_owned(),
        };
        Ok(Command::Activate {
            code: code.to_owned(),
        })
    }

    /// Record a transport or device failure.
    pub fn on_error(&mut self, message: impl Into<String>) {
        self.state = ActivationState::Failed(message.into());
    }

    /// Whether the device has confirmed activation.
    #[must_use]
    pub const fn is_active(&self) -> bool {
        matches!(self.state, ActivationState::Active)
    }
}

/// OTA upgrade state machine.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OtaState {
    /// No upgrade in progress.
    Idle,
    /// Waiting for a `version` report.
    VersionCheck,
    /// Current firmware version known; ready to start OTA.
    Ready {
        /// Firmware version reported by `query version`.
        current: String,
    },
    /// Upgrade running with reported progress 0..=99.
    Updating {
        /// Reported `ota_progress`, 0..=99.
        progress: u8,
    },
    /// Progress 100 reported; device reboots automatically.
    Rebooting,
    /// Upgrade finished; restart recommended to confirm new version.
    Completed {
        /// Firmware version the upgrade started from.
        from: String,
    },
    /// Validation or transport failure.
    Failed(String),
}

/// Tracks version checks and `ota_progress` reports.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OtaFlow {
    /// Current state.
    pub state: OtaState,
    /// Firmware version captured before the upgrade started.
    from: Option<String>,
}

impl Default for OtaFlow {
    fn default() -> Self {
        Self::new()
    }
}

impl OtaFlow {
    /// Start idle.
    #[must_use]
    pub const fn new() -> Self {
        Self {
            state: OtaState::Idle,
            from: None,
        }
    }

    /// Query the current firmware version with `{"version": null}`.
    pub fn query_version(&mut self) -> Command {
        self.state = OtaState::VersionCheck;
        Command::Query("version")
    }

    /// Interpret a `version` value and move to `Ready`.
    pub fn on_version(&mut self, value: &Value) -> Result<String> {
        let version = value
            .as_str()
            .filter(|s| !s.trim().is_empty())
            .ok_or_else(|| Error::RejectedCommand("missing or invalid firmware version".to_owned()))?
            .to_owned();
        self.from = Some(version.clone());
        self.state = OtaState::Ready {
            current: version.clone(),
        };
        Ok(version)
    }

    /// Validate the firmware URL and build the `setting.ota` command.
    pub fn start(&mut self, url: &str) -> Result<Command> {
        validate_ota_url(url)?;
        self.state = OtaState::Updating { progress: 0 };
        Ok(Command::Ota {
            url: url.to_owned(),
        })
    }

    /// Feed an `ota_progress` value from a state or UDP frame.
    pub fn on_progress(&mut self, progress: u8) -> Result<OtaState> {
        if progress > OTA_COMPLETE_PROGRESS {
            self.state = OtaState::Failed("ota_progress out of range".to_owned());
            return Err(Error::RejectedCommand("ota_progress out of range".to_owned()));
        }
        self.state = if progress == OTA_COMPLETE_PROGRESS {
            OtaState::Rebooting
        } else {
            OtaState::Updating { progress }
        };
        Ok(self.state.clone())
    }

    /// Mark the device rebooted and the upgrade finished.
    pub fn complete(&mut self) -> String {
        let from = self
            .from
            .clone()
            .unwrap_or_else(|| "unknown".to_owned());
        self.state = OtaState::Completed { from: from.clone() };
        from
    }

    /// Record a failure.
    pub fn on_error(&mut self, message: impl Into<String>) {
        self.state = OtaState::Failed(message.into());
    }
}

/// Whether a telemetry key carries an OTA progress report.
#[must_use]
pub fn is_ota_progress_key(key: &str) -> bool {
    key == "ota_progress"
}

/// Re-export the strict OTA URL rule for callers building custom flows.
#[must_use]
pub fn check_ota_url(url: &str) -> Result<()> {
    protocol::validate_ota_url(url)
}
