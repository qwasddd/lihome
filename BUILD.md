# 离家 lihome · zcontrol-rs 构建说明

斐讯（zControl）遗产设备的 Rust 重写版：Rust 协议核心 + 可选 SQLite 历史 + JNI + Android Compose 客户端 + CLI。
应用名 **离家 / lihome**，Material 3 浅灰蓝分层风格，图标为橙渐变底 + 白色屋形与拱门。

## 目录结构

```
Cargo.toml / Cargo.lock / schema.sql    Rust 工作区（edition 2024，rust-version 1.85）
src/                                    protocol / device / transport / controller / history / provisioning / jni / error
src/bin/zcontrol-cli.rs                 CLI（12 个子命令）
tests/                                  protocol / controller / history / provisioning 共 27 个测试
android/                                Gradle Kotlin DSL 工程（compileSdk 35，minSdk 26）
  app/src/main/java/com/lxg/lihome/     MainActivity / core/RustBridge / ui/(ZControlApp, TrendChart, theme/Theme)
  app/src/main/res/                     strings(app_name=离家)、自适应图标、背景与前景矢量
  app/src/main/jniLibs/                 buildRust 生成的 .so（不入库，构建时自动产出）
console/                                HTML 原型（app-m3-layered.html 定稿、parity.html 对照表、icon-preview.html 图标预览）
```

## 已在本机验证过的版本组合（Windows，全部安装在 工具链目录）

工具链根目录 `<工具链目录>\`，一键环境脚本：`<工具链目录>\env.sh`（Git Bash `source <工具链目录>/env.sh`）或 `<工具链目录>\env.bat`（CMD）；Rust 源与 crates.io 使用清华镜像，Gradle 缓存与 Cargo target 也重定向到工具链目录。

- Rust 1.101.0（`<工具链目录>\rust`）；`rustup default stable-x86_64-pc-windows-gnu`（无 MSVC 链接器，用 gnu 工具链）
- 链接器：MSYS2 MinGW-w64 gcc 16.2.0（`<工具链目录>\msys64\mingw64\bin` 必须在 PATH 前部）
- Android targets：`aarch64-linux-android`、`armv7-linux-androideabi`；`cargo-ndk 4.1.2`
- JDK 17（Temurin 17.0.21.1+2，`<工具链目录>\jdk17\jdk-17.0.21.1+2`）
- Android SDK（`<工具链目录>\android-sdk`）：cmdline-tools 12.0 + platform-tools + platforms;android-35 + build-tools;35.0.0 + ndk;27.2.12479018
- Gradle 8.11.1（`<工具链目录>\gradle\gradle-8.11.1`，也可用 `android/gradlew`），AGP 8.9.0，Kotlin 2.1.10，Compose BOM 2025.01.00
- settings.gradle.kts 已把阿里云 Maven 镜像排在最前；gradle-wrapper.properties 指向腾讯云镜像
- `android/local.properties` 只配 `sdk.dir`，NDK 版本由 `app/build.gradle.kts` 的 `ndkVersion` 指定

## 构建步骤

```bash
source <工具链目录>/env.sh    # 或按上一节手工设置 JAVA_HOME / ANDROID_HOME / RUSTUP_HOME / CARGO_HOME / PATH

# 1) Rust 侧（测试 + 静态检查，在源码根目录执行）
cargo test --all-features                                   # 29 passed
cargo clippy --all-targets --all-features

# 2) Rust → Android .so（输出到 android/app/src/main/jniLibs/<abi>/libzcontrol_core.so）
cd android
gradle :app:buildRust        # 等价于 cargo ndk -t arm64-v8a -t armeabi-v7a -o app/src/main/jniLibs build --release --features jni,sqlite

# 3) 打包 debug APK（preBuild 已自动依赖 buildRust，无需手工先跑第 2 步）
gradle :app:assembleDebug    # 产物 app/build/outputs/apk/debug/app-debug.apk
```

## ABI 适配范围（仅 ARM32 / ARM64）

本 App 只适配两个 ABI，其余架构（x86 / x86_64 / mips 等）均不产出、不打包：

| Android ABI | Rust target | 说明 |
| --- | --- | --- |
| `arm64-v8a` | `aarch64-linux-android` | 64 位 ARM，满足 Google Play 64 位要求 |
| `armeabi-v7a` | `armv7-linux-androideabi` | 32 位 ARM |

- 唯一真源：`android/app/build.gradle.kts` 的 `supportedAbis`，同时驱动 `defaultConfig.ndk.abiFilters`（同时过滤依赖库传递进来的非 ARM `.so`）与 `:app:buildRust` 的 `cargo ndk -t` 参数。
- 原生库只有 `libzcontrol_core.so`（JNI 层全为 JSON 字符串接口，无按字长变化的结构体布局），没有 CMake / externalNativeBuild。
- 调试注意：x86 / x86_64 模拟器无法运行，会报 `java.lang.UnsatisfiedLinkError`；请使用 ARM 模拟器或 arm32/arm64 真机。
- 打包后核验：`aapt dump badging app-debug.apk | grep native-code` 应只出现 `arm64-v8a` 与 `armeabi-v7a`。

## 换到新电脑时要做的事

1. 装齐上表工具链（rustup 记得 `rustup default stable-x86_64-pc-windows-gnu` 与两个 android target、`cargo install cargo-ndk --version 4.1.2`）。
2. 在 `android/local.properties` 写入 SDK 路径（不写 `ndk.dir`，该文件不入库）：
   ```properties
   sdk.dir=<工具链目录>/android-sdk
   ```
3. `jniLibs/` 与 `target/`、`app/build/` 不入库，按上面第 2、3 步重新生成即可（`preBuild` 已自动依赖 `buildRust`，直接 `assembleDebug` 即可产出含两个 ARM `.so` 的 APK）。

## zM1 固件 OTA 兼容性核查（a2633063/zM1）

结论：**协议完全兼容**，用「本地固件 OTA」可以给刷了 zM1 个人固件的斐讯悟空 M1 升级。

| 核查项 | zM1 固件（wiki 通信协议 / v0.1.4 固件实测） | 本 App |
| --- | --- | --- |
| UDP | 设备监听 10182，广播发往 `255.255.255.255:10181` | `UDP_LISTEN_PORT=10181` / `UDP_COMMAND_PORT=10182` / `UDP_BROADCAST=255.255.255.255` |
| 发现 | `{"cmd":"device report"}` 回 `type_name:"zM1"`、`type:4` | `Discovery::decode` → `DeviceKind::Zm1`，`infer_kind` 也能从 `zM1_xxxx` 名称前缀识别 |
| 版本查询 | `{"mac":"…","version":null}` | `nativeVersion` → `Command::Query("version")` |
| OTA 命令 | `{"mac":"…","setting":{"ota":"<直链>"}}` | `nativeOta` → `OtaFlow::start` → `Command::Ota`，`encode` 自动带 `mac` |
| 进度上报 | `{"mac":"…","ota_progress":100}` | `nativePoll` → `Frame::telemetry()` → UI 进度条 |
| 直链限制 | 不含 `@`、不可重定向、浏览器可直接下载 bin | `validate_ota_url`（http(s)/无 @/无空白/≤256），本地直链 `http://<手机IP>:<端口>/firmware.bin` 为直接下载、无重定向 |
| HTTP 能力 | 固件内 `ota_server.c`/`url.c` 含 `Host: %s:%d`、`GET /%s HTTP/1.1`、`Range: bytes=%d-%d`、`Content-Length`、`OTA md5 check err` | `LocalFirmwareServer` 支持显式端口、Range/206+Content-Range、Content-Length；MD5 位于 `.ota.bin` 镜像内部，无需额外 HTTP 头 |

固件文件（GitHub Releases v0.1.4，最新）：
- `zM1@MK3080B@moc.ota.bin`（600292 B）→ **OTA 只能用这个**
- `zM1@MK3080B@moc.all.bin`（1077968 B）→ 完整 flash 镜像，仅供 JLink/TTL 烧录，误用于 OTA 可能变砖

官方直链 `http://zipzhang.top/zM1/v0.1.4/zM1%40MK3080B%40moc.ota.bin` 用 `%40` 转义了文件名里的 `@`；本 App 生成的本地直链固定为 `/firmware.bin`，天然规避 `@` 限制。App 已在选择文件时拒绝 `.all.bin` 与非 `.bin` 文件并给出中文提示。

操作：手机与 M1 同一 2.4GHz Wi-Fi（关闭 AP 隔离）→ 把 `.ota.bin` 放到手机 → 设备详情页「选择本地固件 (.bin)」→「开始升级」→ 等待 `ota_progress` 到 100% 自动重启。升级期间必须保持 App 在前台（HTTP 服务随页面销毁关闭）。zM1 不需要激活码，详情页已对非 zTC1 设备隐藏激活输入。

## 状态备忘

- Rust：29 测试全过、零警告；`zcontrol_core.dll` 导出 12 个 JNI 符号，与 `RustBridge.kt` 的 12 个 `external fun` 一一对应；cli 子命令含 activate / ota / version / lock / provision-guide。
- Android：`:app:buildRust :app:assembleDebug` BUILD SUCCESSFUL；aapt2 已确认 label=离家、图标为 mipmap ic_launcher（橙渐变 + 屋形 + 拱门门洞与把手，含 monochrome）。
- 真机已验证：ARM64 真机（Android 13 / arm64-v8a），包名 `com.lxg.lihome`、版本 0.1.0 已安装并冷启动无崩溃。未做深色模式 / 主题色切换的实机确认（非本次范围）。
- 本机 工具链目录工具链全量验证通过：`cargo test --all-features` 29 passed；`gradle :app:assembleDebug` BUILD SUCCESSFUL（零 NDK 警告）；`aapt dump badging` 确认 `native-code: 'arm64-v8a' 'armeabi-v7a'`。
- 包名：`com.lxg.lihome`（`namespace`/`applicationId`、Kotlin 源码包与 `src/jni.rs` 的 12 个 `Java_com_lxg_lihome_core_RustBridge_*` 符号同步迁移；改包名时 JNI 符号必须一起改，否则 `UnsatisfiedLinkError`）。
- 真机初始化修复：Android native 进程 cwd 为 `/`，`RustBridge.init("zcontrol.db")` 用相对路径建库会失败且异常被 `runCatching` 吞掉，导致后续 JNI 调用报 `nativeInit() has not been called`。现改为传入 `File(context.filesDir, "zcontrol.db").absolutePath`，并把初始化错误写入 logcat 与状态栏。ARM64 真机（Android 13 / arm64-v8a）实测 `files/zcontrol.db` 正常创建、无初始化错误。
- 设备扫描修复：`nativeDiscover` 原先重复绑定 10181 端口，与启动后 `nativePoll` 持有的 UDP socket 冲突导致必失败且错误被 Kotlin 吞掉；现改为复用 controller 的 UDP socket（`Controller::broadcast` + `next_inbound`），扫描 5 秒且 1.5 秒无结果时补发广播，UI 显示失败原因。`cargo test --all-features` 29 passed（含 `discovery_reuses_bound_udp_socket` 回归测试）。
- 启动闪退修复：`tokio::time::timeout(...)` 写在 `rt.block_on(...)` 的参数位置，在 Tokio runtime 上下文之外构造 timer 会 panic（`there is no reactor running`），经 JNI 边界触发 SIGABRT 闪退（`nativePoll` 与 `nativeDiscover` 两处）。现改为 `rt.block_on(async { tokio::time::timeout(...).await })`；`nativeDiscover` 的计时改用 `std::time::Instant`。同时给 JNI 层安装 Android panic hook（logcat tag `RustPanic`）与 `catch_unwind` 保护，避免后续 panic 直接杀进程且便于定位。真机冷启动实测不再闪退。
- 本地固件 OTA：斐讯官方固件服务已停用，原界面只提供手填固件直链，没有固件来源导致功能不可用。现 `core/LocalFirmwareServer.kt` 在手机局域网 IP 上临时起 HTTP 服务（随机高端口，仅 `GET /firmware.bin`，支持 Range），选择本地 `.bin` 后自动填入 `http://<手机IP>:<端口>/firmware.bin` 并下发 `setting.ota`；`dispatch_command` 也加了 `catch_unwind` 保护。修复固件版本显示 `vnull`（`org.json` 的 `optString` 把 JSON `null` 变成字符串 `"null"`）与「刷新状态」静默无反馈，错误提示改为中文。使用条件：手机与设备在同一 2.4GHz Wi-Fi，升级全程保持 App 前台，设备下载完成后会自动重启。
- 本地 OTA 服务优化：zM1 v0.1.4 固件的 OTA 客户端只发 `GET` + `Connection: close` + `Range: bytes=%d-%d` / `bytes=%d-`（每块新建 TCP 连接，不发 HEAD；`HEAD ` 字符串属于设备自带的 HTTP server）。`LocalFirmwareServer` 现在构造时把整包读入内存（上限 8 MB，`sizeBytes` 取实际读入字节数），每个 Range 请求直接从内存切片写出，去掉原先每请求 `openInputStream` + `skipFully(start)` 的 O(n²) 跳读；异常且尚未响应时回 `500 Internal Server Error`（原先静默断连）。
- 传输保活：本地固件服务活跃且 OTA 未到 100% 期间，给当前 View 设 `keepScreenOn`，防止锁屏/息屏中断下载；到 100% 或失败后自动释放。服务对象持有在 App 根组合，切换底部页签不会停止（Activity 销毁时才停）。
- 传感器上报间隔 `interval` 暴露：新增 `Command::Interval(u16)`（仅 zM1，1..=3600 秒，越界 `RejectedCommand`），JNI `nativeCommand` 接受 `{"type":"interval","seconds":N}`，查询白名单补 `interval`；App 的 zM1 设备详情页新增「传感器上报」卡片（默认 5 秒，输入 1~3600 校验 + 应用按钮）。`cargo test --all-features` 29 passed（新增 `zm1_report_interval_is_encoded_and_validated` 与 controller 能力校验用例）。

## zM1 设备命名与 PM2.5 / 甲醛显示修复

- **设备名称**：用户要求 App 中把 zM1 显示为「斐讯空气检测仪」。固件发现包回报 `name:"zM1_AAF3"`，此前直接沿用。现在 `DeviceKind::display_name()` / `canonical_name()` 把 zM1 firmware 默认名（`zM1_*` / 含「悟空」/ `M1`）统一映射为「斐讯空气检测仪」，同时保留用户自定义名称；`SqliteStore::cached_devices()` 与 `nativeInit` 也会把旧缓存里的 `zM1_XXXX` 归一化并回写数据库，升级后无需重新配网。概览页数据来源标签、详情页标题与上报流水同步改为中文名（协议型号 `kind=zM1` 保持不变）。
- **PM2.5 / 甲醛显示异常根因**：从 `zM1-v0.1.4.ota.bin` 中提取到传感器上报格式串 `{"mac":"%s","temperature":"%d.%d","humidity":"%d.%d","formaldehyde":"%d.%02d","PM25":"%d"}`，并与 [a2633063/zM1 通信协议 wiki](https://github.com/a2633063/zM1/wiki/%E9%80%9A%E4%BF%A1%E5%8D%8F%E8%AE%AE) 核对：固件上报的是**字符串**字段 `PM25`（µg/m³）和 `formaldehyde`（mg/m³），而 App 与历史存储一直按 `pm25` / `hcho` 读取，因此概览、趋势、设备摘要全部显示 `--`。
- **修复**：`Frame::telemetry()` 中新增顶层字段归一化（`PM25`/`pm2.5` → 数值 `pm25`，`formaldehyde`/`HCHO` → 数值 `hcho`，过滤负值与非有限数），嵌套 `za1.PM25` / `za1.formaldehyde` 联动阈值数组保持原语义；`infer_kind()` 用这两个字段识别无 `type_name` 的 zM1 UDP 传感器帧；`Discovery::decode()` 兼容仅含 `type:4` 的发现包；`device_summary()` 增加甲醛摘要；`nativePoll()` 的 `kind` 优先取已登记设备型号。App 详情页新增「空气质量」卡片（PM2.5 / 甲醛 / 温度 / 相对湿度带单位展示）。
- **真机实测**：zM1 `192.168.1.50` 每 5 秒广播一次传感器帧，实测 `{"mac":"a1b2c3d4e5f6","temperature":"16.3","humidity":"82.3","formaldehyde":"0.01","PM25":"25"}`；App 概览页显示「PM2.5 · 斐讯空气检测仪 25 µg/m³」「甲醛 · 斐讯空气检测仪 0.01 mg/m³」，设备列表与详情页标题均显示「斐讯空气检测仪」。`cargo test --all-features` 29 passed（新增 `zm1_firmware_field_aliases_normalize_to_numeric_telemetry`、`zm1_uses_canonical_display_name_and_records_air_quality_history`），真机自测新增 `zm1SensorFieldsAndDisplayNameEndToEnd` 通过。

## 智能家居风格 UI 改版

参照米家 v11（全屋动态看板、状态胶囊、白卡浮层、运行中设备高亮）、Home Assistant 2026.1 移动端（顶部摘要卡 + Tile 网格）与 Apple Home（功能色状态语言、在线高亮）对 `Theme.kt` 与 `ZControlApp.kt` 做了视觉重构，协议与 Rust 核心保持不动：

- **主题层级**：浅色改为「浅灰页面 L0 `0xFFF3F5F9` + 纯白卡片 L2 `0xFFFFFFFF` + 浅灰蓝内嵌 L3」，深色同步拉开层次；新增语义色 `StatusGood` / `StatusModerate` / `StatusPoor` / `StatusOnline`。
- **概览首页**：顶部「我的家」环境看板（PM2.5 大数字 + 空气质量等级胶囊 + 温湿度/甲醛摘要）；一行可横向滚动的状态胶囊；「常用设备」图标卡（按品类显示图标、在线状态点与关键读数，点击直达详情）；「实时数据」改为 2×3 指标 Tile 网格（图标 + 大数字 + 单位 + 来源小字 + 空气质量等级条，解决旧版标签折行与灰卡套灰卡）；趋势头改为指标名 + 大数字 + 涨跌语义色胶囊；「设备动态」替代原流水列表并移除底部重复的「最近设备」。
- **设备页与详情页**：顶部增加在线台数胶囊；底部导航改为悬浮圆角胶囊；设备行与详情身份卡加入品类图标、在线胶囊与关键读数；zM1 详情页「空气质量」改为 2×2 Tile；插口开关改为开启高亮主题色的胶囊开关，保留全部自测依赖文本。
- **空气质量分级**：PM2.5 按 HJ 633（≤35 优 / ≤75 良 / >75 偏高），甲醛按 GB/T 18883-2022（≤0.08 正常 / ≤0.12 偏高 / >0.12 超标）着色。
- **应用图标（方案 A · 离之骨架）**：`ic_launcher_background.xml` 由橙红渐变改为与首页看板一致的深蓝灰→青蓝渐变（`#24344F` → `#2E6F8E`）+ 柔和光晕；`ic_launcher_foreground.xml` 不直接摆汉字，而是把「离」解构融入房子：顶部青绿点（`#5CE0B0`）＝亠之点 / 在线状态，屋顶线＝亠之横，屋内交叉连线＝乂（远程连接），下半房框＝禸（家）；`ic_launcher_monochrome.xml` 为对应全白单色版（Android 13+ 主题图标）。概念对比图见工作区 `logo-concepts.html`。清除所有 `L0/L1/L2/L3` 开发层级标签，改为用户可读副标题。
- **首页刷新与甲醛历史**：右上角无实际用途的 `Info` 按钮已删除，改为仅首页显示的圆形「刷新数据」按钮（扫描中旋转）；全页支持 `PullToRefreshBox` 下拉即时刷新，与顶栏按钮、设备页「扫描设备」共用 `triggerRefresh()`（UDP 发现 → 等待后台 poll 消费新帧 → 刷新设备列表与历史曲线 → 显示「已刷新 HH:mm · N 台在线」）。后台 1.5s 轮询不再覆盖用户显式刷新反馈；概览页顶部仅在刷新中/刷新完成时显示轻量状态条。历史趋势指标新增 `hcho` 甲醛（mg/m³，2 位小数，Rust `HISTORY_FIELDS` 已原生入库）。

## 实机验证（debug 自测 instrumentation）

MIUI 真机（HyperOS）默认 `persist.security.adbinput=0` 且 SELinux 限制写 `/dev/input/*`：`input tap`、`UiDevice.click()`、`monkey`、`sendevent` 全部被拒（`INJECT_EVENTS` / `Permission denied`），且无 root。为此在 **debug 源集** 内置了自测 instrumentation（不进 release）：

- `android/app/src/debug/AndroidManifest.xml`：仅 debug 生效的 `<instrumentation android:name="androidx.test.runner.AndroidJUnitRunner" android:targetPackage="com.lxg.lihome" />`（不单独安装 `com.lxg.lihome.test`，因为 MIUI 拒绝新包安装 `INSTALL_FAILED_USER_RESTRICTED`）。
- `android/app/src/debug/java/com/lxg/lihome/DeviceVerifyTest.kt`：
  - 界面驱动全部走**无障碍节点动作**（`AccessibilityNodeInfo.ACTION_CLICK` / `ACTION_SCROLL_FORWARD|BACKWARD`，在 App 进程内执行，不经输入注入）；文本快照需连续两次一致才采信（Compose 语义树随滚动异步刷新）。
  - MIUI 会拦截被插桩进程自己发起的 `ActivityScenario.launch`（`MIUILOG- Permission Denied Activity` / `Abort background activity starts`），所以先 `am instrument`，再由 `adb shell am start` 拉起页面，测试内轮询「概览」文本。
  - 屏幕自动锁定后 shell 无法唤醒（`input keyevent KEYCODE_WAKEUP` 同样被拒），需要界面驱动的用例要先手动解锁；纯 JNI 用例不依赖界面。
  - `dismissMiuiAdbInputDialog` 辅助用例：若误触 MIUI「USB 调试（安全设置）」弹窗（`com.miui.securitycenter/com.miui.permcenter.install.AdbInputApplyActivity`），用无障碍动作点「取消」。

运行方式（7 条用例）：

```
adb shell "am instrument -w -e class com.lxg.lihome.DeviceVerifyTest#zm1DetailShowsSensorIntervalCard \
  com.lxg.lihome/androidx.test.runner.AndroidJUnitRunner > /data/local/tmp/inst_ui.log 2>&1 & \
  sleep 6; am start -n com.lxg.lihome/.MainActivity; wait; cat /data/local/tmp/inst_ui.log"
adb logcat -d -s LihomeVerify:I

adb shell am instrument -w -e class com.lxg.lihome.DeviceVerifyTest#localFirmwareServerServesDeviceStyleRanges \
  com.lxg.lihome/androidx.test.runner.AndroidJUnitRunner

adb shell am instrument -w -e class com.lxg.lihome.DeviceVerifyTest#zm1IntervalCommandRoundTripOnDevice \
  com.lxg.lihome/androidx.test.runner.AndroidJUnitRunner

adb shell am instrument -w -e class com.lxg.lihome.DeviceVerifyTest#s3UdpDiscoveryAndControlRoundTrip \
  com.lxg.lihome/androidx.test.runner.AndroidJUnitRunner
```

实测结果（2026-12-26 00:43–00:50，真机，手机 `192.168.1.100`，zM1 `192.168.1.50`）：

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| `zm1DetailShowsSensorIntervalCard` | OK | 设备页点「扫描设备」→「扫描完成 · 发现 1 台设备」→ 点设备进入详情（当时固件原名 `zM1_AAF3`，现已统一显示为「斐讯空气检测仪」）；无障碍树读到 `传感器上报`、`显示亮度 · 3 档`、`上报间隔 · 5 秒`、输入框 `5`、`应用上报间隔`；App 内 `UiAutomation.takeScreenshot()` 截图已拉回工作区 `verify_zm1_interval_card.png`（人工查看确认布局与文字） |
| `localFirmwareServerServesDeviceStyleRanges` | OK（20.2s） | 手机 `LocalFirmwareServer` 提供 `http://192.168.1.100:40555/firmware.bin`（600292 B）：整包 GET 200 且 sha256 一致；按设备方式（`Connection: close` + `Range`，每块新建 TCP 连接）10 块 × 64KB 全部 206，`Content-Range`/`Content-Length`/切片字节逐一匹配；`/other.bin` 404；越界 Range 416；`bytes=-16` 尾部 206 匹配。PC 端 curl 经局域网访问同一 URL：`Range: bytes=0-65535` → 206 + `Content-Range: bytes 0-65535/600292` 字节一致；整包 sha256 一致；404/416 正确 |
| `zm1IntervalCommandRoundTripOnDevice` | OK | `RustBridge.command(mac, {"type":"interval","seconds":30})` → `{"interval":30,"mac":"a1b2c3d4e5f6"}`；`seconds=0` 与 `3601` 均被原生编码器拒绝（`command rejected: interval must be within 1..=3600 seconds`）；恢复 `seconds=5` → `{"interval":5,"mac":"a1b2c3d4e5f6"}`；设备列表仍可读 |
| `s3UdpDiscoveryAndControlRoundTrip` | OK（2026-12-26 01:23，5.1s） | 模拟 S3 ESPHome UDP 固件监听 10182：收到 `{"cmd":"device report"}` 回 `type_name=S3` 发现帧 → `RustBridge.devices()` 注册 `S3 排插`；下发 `plug` 命令 → 收到 `{"mac":"a4cf12ab34cd","plug_0":{"on":1}}`；发送无 `type_name`、`name=S3_a4cd` 的状态帧 → `poll()` 入库，`power=35.5`、`voltage=220.1`、`alarm_no_ground=1` 校验通过；使用独立 SQLite 文件，测试后恢复主库 |
| `topBarRefreshScanWorks`（2026-12-26 02:53） | OK | 首页右上角「刷新数据」按钮无障碍点击 → `已刷新 02:53:59 · 发现 1 台设备 · 1 台在线` 提示条出现且不被 1.5s 后台轮询覆盖；顶栏刷新按钮仅在首页显示 |
| `hchoHistoryTrendHasData`（2026-12-26 02:55） | OK | `RustBridge.history("a1b2c3d4e5f6", "hcho", "24h")` 返回 201 条样本（最新 0.01 mg/m³）；滚动到「历史趋势」并点「甲醛」指标 chip，趋势卡显示 `0.01 mg/m³`、最低/均值/最高 0.01、`↑ +0.00 mg/m³`；截图见工作区 `verify_hcho_trend.png` |

**未验证到的点（如实记录）**：`interval` 对设备「传感器上报频率」的实际效果尚未做前后对比 —— 后续实测确认 zM1 v0.1.4 每 5 秒广播一次传感器帧，App 可正常接收并入库（见「zM1 名称与空气质量」一节），但修改 interval 后是否按新周期上报未做计时对比；wiki 中 `interval` 标注为「传感器上报频率，单位为秒，默认值 5」。真机已确证命令可达、编码与越界校验正确，并已恢复默认 5 秒。

## S3 排插（ESPhome 双接入）

参考 [CSDN《S3 排插 改esphome固件 接入Home assistant 源码》](https://blog.csdn.net/wattter/article/details/135609479) 与 [瀚思彼岸 S3 改造帖](https://bbs.hassbian.com/forum.php?mod=viewthread&tid=22264)，提供 `esphome/s3-zcontrol.yaml`：同一份 ESP8266 固件**同时保留 Home Assistant 原生接入（`api:`）和 lihome App 接入（`udp:`）**，无需 MQTT broker，也不需要 Home Assistant 才能用 App。

- 硬件映射（来自文章）：ESP8266 + BL0937，继电器 GPIO5、按键 GPIO13、状态灯 GPIO16、故障灯 GPIO4、零火反接 GPIO12、缺地线 GPIO14；BL0937 的 SEL/CF/CF1 为 GPIO2/GPIO9/GPIO10，SEL 反相，`model: BL0937`，`voltage_divider: 1066`、`current_resistor: 0.001`。
- App 侧协议对接：
  - 发现帧（回复 `{"cmd":"device report"}`）：`{"type_name":"S3","mac":"...","name":"S3 排插","ip":"..."}` → `DeviceKind::S3`（`socket_count=1`）。
  - 下行控制：App 广播 `{"mac":"...","plug_0":{"on":1}}`，固件监听 10182 解析 `plug_0.on` 并切换继电器。
  - 上行状态：每 5 秒及继电器变化时向 10181 广播 `{"mac":"...","name":"S3_<mac后4位>","plug_0":{"on":1},"power":...,"voltage":...,"current":...,"energy":...,"alarm_ln_reverse":0,"alarm_no_ground":0}`。**状态帧不能带 `type_name`**（会被接收端优先判为发现包），类型由 `name` 的 `S3_` 前缀推断。
  - App 侧新增 `DeviceKind::S3`、历史字段 `voltage`/`current`/`energy`、详情页「插口控制」（含 S3）与「用电与安全」卡片（实时功率/电压/电流/累计电量/零火接反/缺地线）。
- HA 侧：`api:` 使用 32 字节 base64 加密密钥（文件内已给出示例，建议自行生成替换），HA 通过 mDNS 自动发现并填入同一密钥即可获得排插电源、功率、电压、电流、累计电量、零火接反、缺地线等实体。
- Flash 取舍：ESP8266 仅 1MB flash，故未启用 `web_server` / `ota` / `captive_portal`；若开启 `ota:` 会切成双槽（单固件上限约 472KB），加上 `api:` 容易超限，后续升级仍建议 USB-TTL 线刷。
- 验证情况：YAML 语法、32 字节 API 密钥、UDP 端口与字段已校验；App 侧通过 `s3UdpDiscoveryAndControlRoundTrip` 真机自测（发现 → `plug_0` 命令 → 状态/计量/安全字段入库，OK）。**未做 ESPHome 固件实际编译与 S3 硬件线刷**（本机 pip 安装 esphome 依赖卡住，且当前无 S3 实物）。首次刷机后需在 YAML 中填写 2.4GHz Wi-Fi 名称/密码，并按需替换 API 密钥；BL0937 读数建议用已知纯阻性负载校准。

## 最终交付与实测状态

本轮收尾的核对结果（2026-12-25）：

| 项 | 实测值 |
| --- | --- |
| 源码包 | `lihome-src-arm32-arm64-checked.zip`（含 `LocalFirmwareServer.kt`、更新后的 `BUILD.md`） |
| APK | `android/app/build/outputs/apk/debug/app-debug.apk`，`com.lxg.lihome` 0.1.0，仅 `arm64-v8a` / `armeabi-v7a` |
| 测试 | `cargo test --all-features` 29 passed；`gradle :app:assembleDebug` BUILD SUCCESSFUL（零警告） |
| 本地 OTA 服务 | 整包内存缓存（8 MB 上限）+ 异常回 500 + `keepScreenOn` 保活；zM1 上报间隔 `interval`（1~3600 秒）已暴露到协议 / JNI / App |
| 实机自测（debug-only instrumentation） | 7 条用例全部 OK：`zm1DetailShowsSensorIntervalCard`、`localFirmwareServerServesDeviceStyleRanges`、`zm1IntervalCommandRoundTripOnDevice`、`s3UdpDiscoveryAndControlRoundTrip`、`zm1SensorFieldsAndDisplayNameEndToEnd`、`topBarRefreshScanWorks`、`hchoHistoryTrendHasData`（详情见「实机验证」与「zM1 名称与空气质量」两节） |
| S3 排插接入 | `esphome/s3-zcontrol.yaml` 同时提供 HA 原生 `api:` 与 lihome App 的 `udp:` 通道；App 已新增 `DeviceKind::S3` 与「用电与安全」卡片，UDP 全链路真机自测通过（未做实机线刷） |
| 手机 Wi-Fi IP | `192.168.1.100/24` |
| 局域网 zM1 | `192.168.1.50`，mac `a1b2c3d4e5f6`，固件原名 `zM1_AAF3`（App 显示「斐讯空气检测仪」），固件 v0.1.4（已是最新版） |
| 固件文件 | `zM1-v0.1.4.ota.bin`，600292 B，SHA256 `20c5e6ae1692e3e047063b637b137635ab9e57711dba7c27ef0eb6cf1390887e`；已推送到手机 `/sdcard/Download/` |
| PC → 手机 TCP | 手机 `nc -l -p 18888`，PC `curl` 实测可达，收到 `Host: 192.168.1.100:18888`（带显式端口）与 `GET / HTTP/1.1`；证明 `Host: %s:%d` 形式的请求能到达手机高端口 |

结论：OTA 链路的协议、固件能力、网络可达性与 App 本地 HTTP 服务实现均已逐项对齐；**未执行实际刷写**。原因是设备已是 v0.1.4 最新版，重刷无收益且存在变砖风险（OTA 中断电 / 传错 `.all.bin` 会损坏设备）。如需实刷，请在设备详情页「选择本地固件 (.bin)」选中 `zM1-v0.1.4.ota.bin` 后手动点「开始升级」，全程保持 App 前台与同一 Wi-Fi。

## 2026-12-26 UI 改版与开发者模式（本次变更）

- **设备中文名**：`DeviceKind::display_name()` 覆盖全部 10 种型号（zTC1 斐讯智能排插 TC1 / zDC1 斐讯智能排插 DC1 / zM1 斐讯空气检测仪 / zA1 斐讯空气净化器 / zS7 斐讯体重秤 / zMOPS MOPS 智能插座 / zRGBW RGBW 彩灯 / ButtonMate 按键伴侣 / zClock 数码管时钟 / S3 S3 智能排插）；`is_default_name()`/`canonical_name()` 识别固件默认名并归一化旧缓存。
- **分型号配网引导**：`provisioning::guide_for(kind)` / `guide_for_code()` 提供 10 种型号各 6 步说明（源自 SmartControl_Android_MQTT 的 `*_activity_link.xml`，zMOPS 按 zMOPS_XXXX 校正）；JNI `nativeProvisionGuide(kind)`；App「设备 → 添加设备」型号选择 + 配网向导，详情页可查看本型号配网方法。
- **JNI 新增** `nativePruneHistory(before_secs)`，供设置页/开发者模式清理历史（`Long.MAX_VALUE` 清空）。
- **UI 结构拆分**：`ui/Common.kt`、`ui/AppState.kt`、`ui/ZControlApp.kt`、`ui/OverviewTab.kt`、`ui/DevicesTab.kt`、`ui/DeviceDetailTab.kt`、`ui/ConnectionTab.kt`、`ui/SettingsTab.kt`、`ui/DeveloperTab.kt`；`Theme.kt` 增加 `ThemeMode`（跟随系统/浅色/深色）重载。
- **修复**：MQTT 密码明文、详情页无返回键处理、连接页常驻不确定进度条、连接按钮无 busy 态、下拉刷新在连接/设置页误触发。
- **设置 → 开发者模式**：开关点击直接打开；子页含运行状态、设备原始 JSON、指令调试台、事件日志、网络自检、数据重置、环境信息、诊断报告复制，以及原「安全层 / OTA 规则 / 电脑刷写」开发向文案。
- **测试**：`cargo test --all-features` 26 passed（新增 `all_device_kinds_map_default_names_to_chinese_labels`、`provisioning_guides_exist_for_every_device_kind`）；`gradle :app:assembleDebug` BUILD SUCCESSFUL。
