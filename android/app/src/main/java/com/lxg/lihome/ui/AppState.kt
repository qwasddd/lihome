package com.lxg.lihome.ui

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lxg.lihome.core.HistoryPoint
import com.lxg.lihome.core.LocalFirmwareServer
import com.lxg.lihome.core.RustBridge
import com.lxg.lihome.core.ZDevice
import com.lxg.lihome.ui.theme.Accent
import com.lxg.lihome.ui.theme.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Central UI state holder shared by every tab (kept in one place so tabs stay declarative). */
@Stable
class AppState(
    val context: Context,
    val prefs: SharedPreferences,
    val scope: CoroutineScope,
) {
    // ---- persisted preferences ----
    var accent by mutableStateOf(
        runCatching { Accent.valueOf(prefs.getString("accent", Accent.Blue.name) ?: Accent.Blue.name) }
            .getOrDefault(Accent.Blue),
    )
        private set
    var themeMode by mutableStateOf(
        runCatching { ThemeMode.valueOf(prefs.getString("theme_mode", ThemeMode.System.name) ?: ThemeMode.System.name) }
            .getOrDefault(ThemeMode.System),
    )
        private set
    var devMode by mutableStateOf(prefs.getBoolean("dev_mode", false))
        private set

    // ---- navigation ----
    var tab by mutableIntStateOf(0)
    var detailMac by mutableStateOf<String?>(null)
    var showKindChooser by mutableStateOf(false)
    var wizardKind by mutableStateOf<String?>(null)
    var showDev by mutableStateOf(false)

    // ---- devices / refresh ----
    var devices by mutableStateOf(emptyList<ZDevice>())
    var status by mutableStateOf("已就绪 · 等待设备上报")
    var scanning by mutableStateOf(false)
    var lastRefresh by mutableStateOf("尚未刷新")
    var initState by mutableStateOf("初始化中…")
    var dbPath by mutableStateOf("")
    var search by mutableStateOf("")
    var deviceFilter by mutableIntStateOf(0) // 0 全部 · 1 在线 · 2 离线
    var metricKey by mutableStateOf("temperature")
    var rangeKey by mutableStateOf("24h")
    var points by mutableStateOf(emptyList<HistoryPoint>())
    val feed = mutableStateListOf<FeedRow>()
    val logs = mutableStateListOf<LogEntry>()

    // ---- connection ----
    var mqttUri by mutableStateOf(prefs.getString("mqtt_uri", "") ?: "")
    var mqttPort by mutableStateOf(prefs.getString("mqtt_port", "1883") ?: "1883")
    var mqttUser by mutableStateOf(prefs.getString("mqtt_user", "") ?: "")
    var mqttPass by mutableStateOf(prefs.getString("mqtt_pass", "") ?: "")
    var mqttConnecting by mutableStateOf(false)
    var mqttConnected by mutableStateOf(false)
    var mqttError by mutableStateOf<String?>(null)
    var mqttSyncing by mutableStateOf(false)
    var mqttSyncNote by mutableStateOf("尚未同步到设备")

    // ---- device detail / OTA ----
    var activationCode by mutableStateOf("")
    var otaUrl by mutableStateOf("")
    var deviceMessage by mutableStateOf("")
    var firmwareServer by mutableStateOf<LocalFirmwareServer?>(null)
    var firmwareBusy by mutableStateOf(false)
    var deviceBusy by mutableStateOf(false)
    val activeServer = AtomicReference<LocalFirmwareServer?>(null)

    // ---- developer console ----
    var devMac by mutableStateOf("")
    var devCommand by mutableStateOf("""{"type":"query","field":"version"}""")
    var devCommandResult by mutableStateOf("")
    var devCommandBusy by mutableStateOf(false)
    var devSelfTest by mutableStateOf("")

    fun log(tag: String, detail: String) {
        logs.add(0, LogEntry(nowTime(), tag, detail))
        while (logs.size > 200) logs.removeAt(logs.lastIndex)
    }

    // ---- preferences ----
    fun updateAccent(value: Accent) {
        accent = value
        prefs.edit().putString("accent", value.name).apply()
    }

    fun updateThemeMode(value: ThemeMode) {
        themeMode = value
        prefs.edit().putString("theme_mode", value.name).apply()
    }

    fun updateDevMode(enabled: Boolean) {
        devMode = enabled
        prefs.edit().putBoolean("dev_mode", enabled).apply()
        if (!enabled) showDev = false
    }

    fun resetPreferences() {
        prefs.edit().clear().apply()
        accent = Accent.Blue
        themeMode = ThemeMode.System
        devMode = false
        showDev = false
        mqttUri = ""
        mqttPort = "1883"
        mqttUser = ""
        mqttPass = ""
        mqttConnected = false
        mqttError = null
        mqttSyncNote = "尚未同步到设备"
        log("PREFS", "界面偏好与 MQTT 配置已重置")
    }

    // ---- history ----
    fun reloadHistory() {
        val cfg = metrics.firstOrNull { it.field == metricKey } ?: return
        val mac = macForField(devices, cfg) ?: return
        scope.launch {
            val rows = withContext(Dispatchers.IO) {
                runCatching { RustBridge.history(mac, cfg.field, rangeKey) }.getOrDefault(emptyList())
            }
            points = rows
        }
    }

    // ---- discovery / refresh ----
    fun triggerRefresh() {
        if (scanning) return
        scanning = true
        status = "刷新中 · 正在扫描并同步实时数据 ..."
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { RustBridge.discover() } }
            val found = result.getOrDefault(emptyList())
            // Give the 1.5s background poll loop one beat to consume freshly broadcast frames.
            delay(900)
            devices = withContext(Dispatchers.IO) { runCatching { RustBridge.devices() }.getOrDefault(emptyList()) }
            reloadHistory()
            val error = result.exceptionOrNull()?.message
            val stamp = nowTime()
            val online = devices.count { it.online }
            status = when {
                error != null -> "刷新失败：$error"
                found.isEmpty() -> "已刷新 $stamp · $online 台在线（未发现新设备，请确认手机与设备在同一 2.4GHz Wi-Fi）"
                else -> "已刷新 $stamp · 发现 ${found.size} 台设备 · $online 台在线"
            }
            lastRefresh = "$stamp · ${if (error != null) "失败：$error" else "发现 ${found.size} 台 / 在线 $online 台"}"
            log("SCAN", "UDP 发现：${if (error != null) "失败 $error" else "发现 ${found.size} 台，在线 $online 台"}")
            scanning = false
        }
    }

    // ---- background polling ----
    suspend fun runPollLoop() {
        // Android's native process cwd is "/", so a relative DB path is not
        // writable; always use the app-private files directory.
        val path = File(context.filesDir, "zcontrol.db").absolutePath
        dbPath = path
        val initResult = withContext(Dispatchers.IO) { runCatching { RustBridge.init(path) } }
        val initError = initResult.exceptionOrNull()?.message
        if (initError != null) {
            Log.e("RustBridge", "nativeInit failed: $initError")
            initState = "初始化失败：$initError"
            status = "初始化失败：$initError"
            log("CORE", "初始化失败：$initError")
            return
        }
        initState = "已初始化 · $path"
        log("CORE", "原生核心已初始化，数据库：$path")
        while (true) {
            val fresh = withContext(Dispatchers.IO) { runCatching { RustBridge.poll() }.getOrNull() }
            if (fresh != null) {
                val known = devices.firstOrNull { it.mac == fresh.mac }
                val name = known?.name ?: fresh.mac.takeLast(4)
                val label = kindLabel(known?.kind ?: fresh.kind)
                val summary = fresh.payload?.toString()?.take(96) ?: "状态同步"
                feed.add(0, FeedRow(nowTime(), "$name · $label", summary, fresh.type))
                while (feed.size > 30) feed.removeAt(feed.lastIndex)
                log("FRAME", "${fresh.type} · ${fresh.mac} · ${fresh.kind} · ${fresh.payload?.toString() ?: "null"}")
            }
            val latest = withContext(Dispatchers.IO) { runCatching { RustBridge.devices() }.getOrDefault(emptyList()) }
            devices = latest
            // Keep explicit action feedback (refresh / error) until the next user action.
            if (!scanning && status.startsWith("已就绪")) {
                status = "已就绪 · ${latest.count { it.online }} 台设备在线"
            }
            if (devMac.isBlank() || latest.none { it.mac == devMac }) {
                devMac = latest.firstOrNull()?.mac ?: ""
            }
            reloadHistory()
            delay(1500)
        }
    }

    // ---- firmware picker ----
    fun onFirmwarePicked(uri: Uri) {
        firmwareBusy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                    val size = runCatching {
                        context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
                    }.getOrNull() ?: 0L
                    val name = runCatching {
                        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                        }
                    }.getOrNull() ?: "firmware.bin"
                    // zM1/zTC1 releases ship both "*.all.bin" (full flash image for
                    // JLink/TTL) and "*.ota.bin" (the OTA image). Feeding all.bin to the
                    // device's OTA downloader can brick it, so refuse it explicitly.
                    require(name.endsWith(".bin", ignoreCase = true)) {
                        "请选择 .bin 固件文件（zM1 为 *.ota.bin）"
                    }
                    require(!name.endsWith(".all.bin", ignoreCase = true)) {
                        "这是 JLink/TTL 烧录用完整镜像（*.all.bin），OTA 必须用 *.ota.bin"
                    }
                    activeServer.get()?.stop()
                    LocalFirmwareServer(context.contentResolver, uri, name, size).also {
                        activeServer.set(it)
                    }
                }
            }
            firmwareBusy = false
            result.onSuccess { server ->
                firmwareServer = server
                otaUrl = server.url
                deviceMessage = "已就绪：${server.fileName}（${server.sizeBytes / 1024} KB）\n点「开始升级」下发；升级期间请保持 App 前台与 Wi-Fi 连接"
                log("OTA", "本地固件服务已启动：${server.url}（${server.sizeBytes} B）")
            }.onFailure { e ->
                deviceMessage = "准备固件失败：${friendlyNativeError(e.message ?: "未知错误")}"
                log("OTA", "准备固件失败：${e.message}")
            }
        }
    }

    // ---- commands ----
    fun sendCommand(mac: String, cmd: JSONObject, onDone: ((Boolean, String) -> Unit)? = null) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { RustBridge.command(mac, cmd) } }
            result.onSuccess {
                log("CMD", "${cmd.optString("type")} → $mac 成功：${it.toString().take(240)}")
                onDone?.invoke(true, it.toString())
            }.onFailure {
                val msg = friendlyNativeError(it.message ?: "未知错误")
                log("CMD", "${cmd.optString("type")} → $mac 失败：${it.message}")
                deviceMessage = "指令发送失败：$msg"
                onDone?.invoke(false, msg)
            }
        }
    }

    // ---- MQTT ----
    fun connectMqtt() {
        if (mqttConnecting) return
        val uri = mqttUri.trim()
        val port = mqttPort.toIntOrNull()
        if (uri.isEmpty()) {
            mqttError = "请填写服务器地址"
            return
        }
        if (port == null || port !in 1..65535) {
            mqttError = "端口需为 1~65535 之间的整数"
            return
        }
        mqttConnecting = true
        mqttError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { RustBridge.setMqtt(uri, port, mqttUser.trim(), mqttPass) }
            }
            mqttConnecting = false
            result.onSuccess {
                mqttConnected = true
                prefs.edit()
                    .putString("mqtt_uri", uri)
                    .putString("mqtt_port", port.toString())
                    .putString("mqtt_user", mqttUser)
                    .putString("mqtt_pass", mqttPass)
                    .apply()
                log("MQTT", "已连接 $uri:$port")
            }.onFailure {
                mqttConnected = false
                mqttError = friendlyNativeError(it.message ?: "连接失败")
                log("MQTT", "连接失败：${it.message}")
            }
        }
    }

    fun syncMqttToDevice() {
        if (mqttSyncing) return
        val mac = devices.firstOrNull { it.online }?.mac ?: devices.firstOrNull()?.mac
        if (mac == null) {
            mqttSyncNote = "没有可同步的设备，请先扫描发现设备"
            return
        }
        if (mqttUri.isBlank()) {
            mqttSyncNote = "请先填写服务器地址"
            return
        }
        mqttSyncing = true
        scope.launch {
            val cmd = JSONObject()
                .put("type", "mqtt")
                .put("uri", mqttUri.trim())
                .put("port", mqttPort.toIntOrNull() ?: 1883)
                .put("user", mqttUser.trim())
                .put("password", mqttPass)
            val result = withContext(Dispatchers.IO) { runCatching { RustBridge.command(mac, cmd) } }
            mqttSyncing = false
            result.onSuccess {
                val name = devices.firstOrNull { it.mac == mac }?.name ?: mac.takeLast(4)
                mqttSyncNote = "已同步到「$name」· ${nowTime()}（重启设备后生效）"
                log("MQTT", "配置已同步到 $mac")
            }.onFailure {
                mqttSyncNote = "同步失败：${friendlyNativeError(it.message ?: "未知错误")}"
                log("MQTT", "同步失败：${it.message}")
            }
        }
    }

    // ---- history maintenance ----
    fun pruneHistory(keepDays: Int?, onDone: (Result<Int>) -> Unit = {}) {
        scope.launch {
            val cutoff = if (keepDays == null) {
                Long.MAX_VALUE
            } else {
                (System.currentTimeMillis() / 1000 - keepDays.toLong() * 86400L).coerceAtLeast(0L)
            }
            val result = withContext(Dispatchers.IO) { runCatching { RustBridge.pruneHistory(cutoff) } }
            result.onSuccess { log("DATA", "清理历史：删除 $it 条（keepDays=${keepDays ?: "全部"})") }
                .onFailure { log("DATA", "清理历史失败：${it.message}") }
            onDone(result)
        }
    }

    fun dbSizeBytes(): Long = runCatching { File(dbPath).length() }.getOrDefault(0L)

    fun formattedDbSize(): String {
        val bytes = dbSizeBytes()
        return when {
            bytes <= 0L -> "--"
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
        }
    }
}
