package com.lxg.lihome.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.core.RustBridge
import com.lxg.lihome.ui.theme.L2
import com.lxg.lihome.ui.theme.L3
import com.lxg.lihome.ui.theme.OnSurface
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import com.lxg.lihome.ui.theme.StatusModerate
import com.lxg.lihome.ui.theme.StatusOnline
import com.lxg.lihome.ui.theme.StatusPoor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private val commandTemplates = listOf(
    "查询版本" to """{"type":"query","field":"version"}""",
    "查询激活" to """{"type":"query","field":"lock"}""",
    "查询上报间隔" to """{"type":"query","field":"interval"}""",
    "插口 0 开" to """{"type":"plug","index":0,"on":true}""",
    "插口 0 关" to """{"type":"plug","index":0,"on":false}""",
    "亮度 3 档" to """{"type":"brightness","level":3}""",
    "上报间隔 5 秒" to """{"type":"interval","seconds":5}""",
    "风速 2 档" to """{"type":"fan","level":2}""",
    "MQTT 配置" to """{"type":"mqtt","uri":"192.168.1.10","port":1883,"user":"","password":""}""",
    "重启设备" to """{"type":"restart"}""",
)

@Composable
internal fun DeveloperTab(state: AppState) {
    val context = LocalContext.current
    var expandedMac by remember { mutableStateOf<String?>(null) }
    var showClearAllDialog by remember { mutableStateOf(false) }
    var showResetPrefsDialog by remember { mutableStateOf(false) }
    var dataMessage by remember { mutableStateOf("") }
    var reportMessage by remember { mutableStateOf("") }
    var udpTesting by remember { mutableStateOf(false) }
    var fwTesting by remember { mutableStateOf(false) }

    val pkg = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull() }
    val versionName = pkg?.versionName ?: "0.1.0"
    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        pkg?.longVersionCode ?: 1L
    } else {
        @Suppress("DEPRECATION")
        (pkg?.versionCode ?: 1).toLong()
    }

    fun buildReport(): String = buildString {
        appendLine("离家 lihome 诊断报告 · ${nowTime()}")
        appendLine("版本：$versionName ($versionCode) · 包名：${context.packageName}")
        appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ABI ${Build.SUPPORTED_ABIS.joinToString(",")}")
        appendLine("核心：${state.initState}")
        appendLine("数据库：${state.dbPath}（${state.formattedDbSize()}）")
        appendLine("最近刷新：${state.lastRefresh}")
        appendLine(
            "MQTT：" + when {
                state.mqttConnected -> "已连接 ${state.mqttUri.trim()}:${state.mqttPort}"
                state.mqttError != null -> "连接失败 ${state.mqttError}"
                else -> "未配置"
            },
        )
        appendLine("设备侧同步：${state.mqttSyncNote}")
        appendLine(
            "本地固件服务：" + (state.firmwareServer?.let { "${it.url} · ${it.fileName} · ${it.sizeBytes} B" } ?: "未启动"),
        )
        appendLine("设备数：${state.devices.size}（在线 ${state.devices.count { it.online }}）")
        state.devices.forEach { d ->
            appendLine("  - ${d.name} [${d.kind}] ${d.mac} ip=${d.ip ?: "-"} fw=${d.firmware ?: "-"} online=${d.online}")
            appendLine("    telemetry=${d.telemetry}")
        }
        appendLine("--- 事件日志（最近 ${minOf(state.logs.size, 80)} 条）---")
        state.logs.take(80).forEach { appendLine("${it.time} [${it.tag}] ${it.detail}") }
    }

    fun runUdpSelfTest() {
        if (udpTesting) return
        udpTesting = true
        state.devSelfTest = "UDP 发现自检中…"
        state.scope.launch {
            val started = System.currentTimeMillis()
            val result = withContext(Dispatchers.IO) { runCatching { RustBridge.discover() } }
            val elapsed = System.currentTimeMillis() - started
            val text = result.fold(
                { list ->
                    "UDP 发现：耗时 ${elapsed} ms · 收到 ${list.size} 帧" +
                        if (list.isEmpty()) "（未发现设备，请确认同一 2.4GHz Wi-Fi）"
                        else "：" + list.joinToString("；") { "${it.name}[${it.kind}] ${it.mac} ${it.ip ?: "-"}" }
                },
                { "UDP 发现失败：${it.message}" },
            )
            state.devSelfTest = text
            state.log("SELFTEST", text)
            udpTesting = false
        }
    }

    fun runFirmwareSelfTest() {
        val server = state.firmwareServer
        if (server == null) {
            state.devSelfTest = "本地固件服务未启动：请先在设备详情页选择本地固件"
            return
        }
        if (fwTesting) return
        fwTesting = true
        state.devSelfTest = "本地固件服务自检中…"
        state.scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (URL(server.url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3000
                        readTimeout = 5000
                        setRequestProperty("Range", "bytes=0-1023")
                        setRequestProperty("Connection", "close")
                    }
                    val code = conn.responseCode
                    val contentRange = conn.getHeaderField("Content-Range") ?: "-"
                    val contentLength = conn.getHeaderField("Content-Length") ?: "-"
                    val bytes = conn.inputStream.use { it.readBytes().size }
                    conn.disconnect()
                    "Range 自检：HTTP $code · Content-Range=$contentRange · Content-Length=$contentLength · 读到 $bytes 字节（文件 ${server.sizeBytes} 字节）"
                }.getOrElse { "自检失败：${it.message}" }
            }
            state.devSelfTest = text
            state.log("SELFTEST", text)
            fwTesting = false
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // ---- banner ----
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(StatusModerate.copy(alpha = 0.14f)).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Build, contentDescription = null, tint = StatusModerate, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("开发者模式已开启", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = OnSurface)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "本页展示底层原始数据与调试工具，仅用于排查设备故障；普通使用可在设置中关闭开发者模式。",
                fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
            )
            Spacer(Modifier.height(6.dp))
            SecondaryPillButton("关闭开发者模式", null) { state.updateDevMode(false) }
        }

        // ---- A. runtime status ----
        SectionLabel("A · 运行状态", "实时")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            KeyValue("核心状态", state.initState)
            KeyValue("数据库", if (state.dbPath.isBlank()) "--" else "${state.dbPath}（${state.formattedDbSize()}）")
            KeyValue("最近刷新", state.lastRefresh)
            KeyValue("设备数量", "${state.devices.size} 台 · 在线 ${state.devices.count { it.online }} 台")
            KeyValue("UDP 端口", "10181 收 / 10182 发 · ${if (state.scanning) "扫描中" else "空闲"}")
            KeyValue(
                "本地固件服务",
                state.firmwareServer?.let { "${it.url} · ${it.fileName} · ${it.sizeBytes / 1024} KB" } ?: "未启动",
            )
            KeyValue("MQTT", if (state.mqttConnected) "已连接 ${state.mqttUri.trim()}:${state.mqttPort}" else if (state.mqttError != null) "失败：${state.mqttError}" else "未配置")
            KeyValue("当前状态栏文案", state.status)
        }

        // ---- B. raw device JSON ----
        SectionLabel("B · 设备原始数据", "完整 JSON")
        if (state.devices.isEmpty()) {
            Text("暂无设备数据（先扫描发现设备）", fontSize = 13.sp, color = OnSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
        } else {
            state.devices.forEach { d ->
                val expanded = expandedMac == d.mac
                val raw = remember(d) {
                    JSONObject().apply {
                        put("mac", d.mac)
                        put("kind", d.kind)
                        put("name", d.name)
                        put("ip", d.ip ?: JSONObject.NULL)
                        put("firmware", d.firmware ?: JSONObject.NULL)
                        put("online", d.online)
                        put("summary", d.summary)
                        put("telemetry", d.telemetry)
                    }.toString(2)
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(L2)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { expandedMac = if (expanded) null else d.mac }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(d.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${d.kind} · ${d.mac} · ${if (d.online) "online" else "offline"}", fontSize = 11.sp, color = OnSurfaceVariant)
                        }
                        Icon(
                            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) "收起" else "展开",
                            tint = OnSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    if (expanded) {
                        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(L3).padding(10.dp)) {
                                Text(raw, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = OnSurface, lineHeight = 15.sp)
                            }
                            Spacer(Modifier.height(8.dp))
                            SecondaryPillButton("复制 JSON", Icons.Rounded.ContentCopy) {
                                copyToClipboard(context, "device-${d.mac}", raw)
                            }
                        }
                    }
                }
            }
        }

        // ---- C. command console ----
        SectionLabel("C · 指令调试台", "JSON 直发")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Text("选择设备", fontSize = 12.sp, color = OnSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.devices.isEmpty()) {
                    Text("暂无设备，请先扫描发现", fontSize = 12.sp, color = OnSurfaceVariant)
                }
                state.devices.forEach { d ->
                    FilterChip(
                        selected = state.devMac == d.mac,
                        onClick = { state.devMac = d.mac },
                        label = { Text("${d.name} · ${d.mac.takeLast(4)}", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                            containerColor = L3,
                            labelColor = OnSurfaceVariant,
                        ),
                        border = null,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("命令模板", fontSize = 12.sp, color = OnSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                commandTemplates.forEach { (label, json) ->
                    FilterChip(
                        selected = state.devCommand == json,
                        onClick = {
                            state.devCommand = json
                            state.devCommandResult = ""
                        },
                        label = { Text(label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                            containerColor = L3,
                            labelColor = OnSurfaceVariant,
                        ),
                        border = null,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.devCommand,
                onValueChange = { state.devCommand = it },
                label = { Text("命令 JSON（可手动修改）", fontSize = 12.sp) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("发送到设备", state.devCommandBusy, Icons.Rounded.PlayArrow, Modifier.weight(1f)) {
                    val mac = state.devMac
                    if (mac.isBlank()) {
                        state.devCommandResult = "请先选择设备（设备列表为空时需先扫描发现）"
                    } else {
                        val parsed = runCatching { JSONObject(state.devCommand) }
                        parsed.onSuccess { cmd ->
                            state.devCommandBusy = true
                            state.sendCommand(mac, cmd) { ok, text ->
                                state.devCommandBusy = false
                                state.devCommandResult = if (ok) "成功 · 返回：\n$text" else "失败：$text"
                            }
                        }.onFailure {
                            state.devCommandResult = "JSON 解析失败：${it.message}"
                        }
                    }
                }
                SecondaryPillButton("清空结果", null) { state.devCommandResult = "" }
            }
            if (state.devCommandResult.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(L3).padding(10.dp)) {
                    Text(state.devCommandResult, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = OnSurface, lineHeight = 16.sp)
                }
            }
        }

        // ---- D. event log ----
        SectionLabel("D · 事件日志", "最近 ${state.logs.size} 条 / 上限 200")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryPillButton("复制全部", Icons.Rounded.ContentCopy, Modifier.weight(1f)) {
                    val text = state.logs.joinToString("\n") { "${it.time} [${it.tag}] ${it.detail}" }
                    copyToClipboard(context, "lihome-log", text)
                }
                SecondaryPillButton("清空日志", Icons.Rounded.Delete, Modifier.weight(1f)) {
                    state.logs.clear()
                }
            }
            Spacer(Modifier.height(10.dp))
            if (state.logs.isEmpty()) {
                Text("暂无日志：设备上报、指令下发与扫描结果会记录在这里。", fontSize = 12.sp, color = OnSurfaceVariant)
            } else {
                state.logs.take(40).forEach { entry ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(entry.time, fontSize = 10.sp, color = OnSurfaceVariant, fontFamily = FontFamily.Monospace)
                            Spacer(Modifier.size(6.dp))
                            Text(entry.tag, fontSize = 10.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary, fontFamily = FontFamily.Monospace)
                        }
                        Text(entry.detail, fontSize = 11.sp, color = OnSurface, lineHeight = 16.sp, fontFamily = FontFamily.Monospace)
                    }
                }
                if (state.logs.size > 40) {
                    Text("仅显示最近 40 条，复制或导出报告可获取更多。", fontSize = 11.sp, color = OnSurfaceVariant)
                }
            }
        }

        // ---- E. network self test ----
        SectionLabel("E · 网络自检")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryPillButton("UDP 发现自检", Icons.Rounded.Refresh, Modifier.weight(1f)) { runUdpSelfTest() }
                SecondaryPillButton("本地固件服务自检", Icons.Rounded.Refresh, Modifier.weight(1f)) { runFirmwareSelfTest() }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "• UDP 发现自检：广播 device report，统计耗时与收到帧数。\n" +
                    "• 本地固件服务自检：对当前固件地址发起 Range: bytes=0-1023 请求，校验 206 / Content-Range。\n" +
                    "• MQTT 连接测试请在「连接」页执行。",
                fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
            )
            if (state.devSelfTest.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(L3).padding(10.dp)) {
                    Text(state.devSelfTest, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = OnSurface, lineHeight = 16.sp)
                }
            }
        }

        // ---- F. data & reset ----
        SectionLabel("F · 数据与重置")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            KeyValue("历史数据库", "zcontrol.db · ${state.formattedDbSize()}")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryPillButton("清理 30 天前历史", Icons.Rounded.Delete, Modifier.weight(1f)) {
                    state.pruneHistory(30) { result ->
                        dataMessage = result.fold({ "已清理 30 天前历史：删除 $it 条" }, { "清理失败：${it.message}" })
                    }
                }
                SecondaryPillButton("清空全部历史", Icons.Rounded.Delete, Modifier.weight(1f)) {
                    showClearAllDialog = true
                }
            }
            Spacer(Modifier.height(8.dp))
            SecondaryPillButton("重置界面偏好（配色 / MQTT / 开发者开关）", null, Modifier.fillMaxWidth()) {
                showResetPrefsDialog = true
            }
            if (dataMessage.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(dataMessage, fontSize = 12.sp, color = OnSurfaceVariant)
            }
        }

        // ---- G. environment ----
        SectionLabel("G · 环境信息")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            KeyValue("应用版本", "$versionName（$versionCode）")
            KeyValue("包名", context.packageName)
            KeyValue("Rust 核心", "zcontrol-core 0.1.0（edition 2024）")
            KeyValue("原生库", "libzcontrol_core.so")
            KeyValue("设备 ABI", Build.SUPPORTED_ABIS.joinToString(", "))
            KeyValue("Android", "${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            KeyValue("机型", "${Build.MANUFACTURER} ${Build.MODEL}")
        }

        // ---- H. export report ----
        SectionLabel("H · 导出诊断报告")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Text(
                "汇总运行状态、设备原始数据、环境信息与最近日志，复制后可粘贴发送给开发者排查。",
                fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("复制诊断报告", false, Icons.Rounded.ContentCopy, Modifier.weight(1f)) {
                    val report = buildReport()
                    copyToClipboard(context, "lihome-report", report)
                    reportMessage = "已复制诊断报告（${report.length} 字符）"
                }
            }
            if (reportMessage.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(reportMessage, fontSize = 12.sp, color = StatusOnline)
            }
        }

        // ---- protocol rules (moved out of user-facing screens) ----
        SectionLabel("协议与校验规则", "开发向说明")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Text(
                "白名单校验：所有下行指令经 Command::encode 严格校验——仅允许已登记字段；按设备型号检查能力（插口仅 zTC1/zDC1/zMOPS/S3，亮度仅 zM1/zClock/zRGBW，风速仅 zA1，上报间隔仅 zM1 且 1~3600 秒）；定时 5 组全字段有效；单帧不超过 1023 字节；MAC 必填。\n\n" +
                    "OTA 直链规则：必须 http(s) 开头、不含 @ 或空白、长度不超过 256；zM1 只能使用 *.ota.bin（约 600KB），*.all.bin 是 JLink/TTL 烧录用完整镜像，误用可能变砖；本地固件服务固定以 /firmware.bin 提供直链，天然规避官方直链中的 @ 字符。\n\n" +
                    "电脑刷写：官方服务停用的设备需通过 adb / USB-TTL 刷入 z 系列固件后再配网；S3 排插使用 esphome/s3-zcontrol.yaml 刷写（ESP8266 + BL0937），未做 ESPHome 固件实际编译与线刷验证。",
                fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 19.sp,
            )
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showClearAllDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllDialog = false },
            title = { Text("清空全部历史数据？", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text("将删除数据库中的全部遥测历史记录，设备列表会保留；此操作不可恢复。", fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showClearAllDialog = false
                    state.pruneHistory(null) { result ->
                        dataMessage = result.fold({ "已清空历史：删除 $it 条" }, { "清空失败：${it.message}" })
                    }
                }) { Text("清空", color = StatusPoor) }
            },
            dismissButton = { TextButton(onClick = { showClearAllDialog = false }) { Text("取消") } },
        )
    }
    if (showResetPrefsDialog) {
        AlertDialog(
            onDismissRequest = { showResetPrefsDialog = false },
            title = { Text("重置界面偏好？", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text("将恢复默认强调色、深色模式改为跟随系统，并清除已保存的 MQTT 配置与开发者模式开关；不会删除设备与历史数据。", fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showResetPrefsDialog = false
                    state.resetPreferences()
                    dataMessage = "界面偏好已重置"
                }) { Text("重置", color = StatusPoor) }
            },
            dismissButton = { TextButton(onClick = { showResetPrefsDialog = false }) { Text("取消") } },
        )
    }
}
