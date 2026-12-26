# 离家 lihome · zcontrol-rs

斐讯（zControl）遗产设备的 Rust 重写版：Rust 协议核心 + 可选 SQLite 历史 + JNI + Android Compose 客户端 + CLI。

应用名 **离家 / lihome**，Material 3 浅灰蓝分层风格，图标为蓝灰渐变底 + 「离」字解构的屋形与拱门。

## 支持的设备

| 协议代号 | 中文显示名 | 能力 |
| --- | --- | --- |
| zM1 | 斐讯空气检测仪 | PM2.5 / 甲醛 / 温湿度、亮度、上报间隔、OTA |
| zTC1 | 斐讯智能排插 TC1 | 4 路插口、定时、激活码、OTA |
| zDC1 | 斐讯智能排插 DC1 | 2 路插口、OTA |
| zA1 | 斐讯空气净化器 | 风速档位、激活码、OTA |
| zS7 | 斐讯体重秤 | 体重 |
| zMOPS | MOPS 智能插座 | 单路插口 |
| zRGBW | RGBW 彩灯 | 亮度 |
| ButtonMate | 按键伴侣 | 墙壁开关 |
| zClock | 数码管时钟 | 亮度 |
| S3 | S3 智能排插 | ESPHome 双接入，插口 / 功率 / 电压 / 电流 / 电量 / 用电安全 |

## 主要功能

- **协议核心（Rust）**：UDP 广播（10181 / 10182）与 MQTT 双传输；下行指令严格白名单校验；设备状态、遥测归一化与历史入库（SQLite）。
- **Android 客户端（Kotlin / Jetpack Compose）**
  - 概览：全屋环境看板、常用设备、实时数据 Tile、可交互历史趋势、设备动态。
  - 设备：列表置顶 + 搜索 / 在线离线过滤；**添加设备**按型号给出配网步骤；设备详情支持插口控制、用电与安全、空气质量、亮度、上报间隔、激活与本地固件 OTA。
  - 连接：UDP / MQTT / 设备侧同步三行状态；自建 MQTT 服务器配置与一键同步到设备。
  - 设置：强调色与深色模式（跟随系统 / 浅色 / 深色）、网络与存储、**开发者模式**（运行状态、设备原始 JSON、指令调试台、事件日志、网络自检、诊断报告导出）。
- **CLI**：`zcontrol-cli` 提供 activate / ota / version / lock / provision-guide 等 12 个子命令。
- **仅 ARM**：只打包 `arm64-v8a` 与 `armeabi-v7a`（x86 模拟器无法运行）。

## 目录结构

```
Cargo.toml / Cargo.lock / schema.sql    Rust 工作区（edition 2024，rust-version 1.85）
src/                                    protocol / device / transport / controller / history / provisioning / jni / error
src/bin/zcontrol-cli.rs                 CLI
tests/                                  protocol / controller / history 测试
android/                                Gradle Kotlin DSL 工程（compileSdk 35，minSdk 26）
  app/src/main/java/com/lxg/lihome/     MainActivity / core/(RustBridge, LocalFirmwareServer)
                                        ui/(ZControlApp, AppState, Common, OverviewTab, DevicesTab,
                                             DeviceDetailTab, ConnectionTab, SettingsTab, DeveloperTab,
                                             TrendChart, theme/Theme)
esphome/s3-zcontrol.yaml                S3 排插 ESPHome 固件配置（HA api + lihome UDP 双接入）
console/                                HTML 原型与图标预览
BUILD.md                                详细构建说明、真机验证记录与状态备忘
```

## 构建

```bash
cargo test --all-features        # Rust 测试
cd android
gradle :app:buildRust            # cargo ndk 产出 arm64-v8a / armeabi-v7a 的 libzcontrol_core.so
gradle :app:assembleDebug        # 产出 app/build/outputs/apk/debug/app-debug.apk
```

前置工具链（Rust + 两个 Android target + cargo-ndk、JDK 17、Android SDK 35 / NDK 27.2.12479018、Gradle 8.11.1）与详细步骤见 [BUILD.md](BUILD.md)。

## 致谢

- 协议与配网步骤参考 [a2633063/SmartControl_Android_MQTT](https://github.com/a2633063/SmartControl_Android_MQTT) 及 zTC1 / zDC1 / zA1 / zM1 / zS7 / zClock / zMOPS / zRGBW / ButtonMate 等固件项目。
- S3 排插 ESPHome 接入参考相关社区改造文章。

## 许可

[MIT](LICENSE)
