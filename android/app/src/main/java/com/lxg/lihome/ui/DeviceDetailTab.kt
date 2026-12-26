package com.lxg.lihome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.DeviceThermostat
import androidx.compose.material.icons.rounded.Power
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.core.RustBridge
import com.lxg.lihome.core.ZDevice
import com.lxg.lihome.ui.theme.L2
import com.lxg.lihome.ui.theme.L3
import com.lxg.lihome.ui.theme.L4
import com.lxg.lihome.ui.theme.OnSurface
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import com.lxg.lihome.ui.theme.StatusOnline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToInt

@Composable
internal fun DeviceDetailTab(state: AppState, mac: String, onPickFirmware: () -> Unit) {
    val device = state.devices.firstOrNull { it.mac == mac }
    if (device == null) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("设备未加载", fontSize = 13.sp, color = OnSurfaceVariant)
        }
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionLabel("设备身份")
        IdentityCard(device)

        if (device.kind in setOf("zTC1", "zDC1", "zMOPS", "S3")) {
            SectionLabel("插口控制", "点击切换开关")
            SocketCard(state, device)
        }
        if (device.kind == "S3") {
            SectionLabel("用电与安全")
            PowerSafetyCard(device)
        }
        if (device.kind == "zM1") {
            SectionLabel("空气质量")
            AirQualityCard(device)
            BrightnessCard(state, device)
            IntervalCard(state, device)
        }
        if (device.kind == "zA1") {
            SectionLabel("风速档位")
            FanCard(state, device)
        }
        SectionLabel("激活与固件 OTA")
        FirmwareCard(state, device, onPickFirmware)
        SectionLabel("实时指标", "已整理为中文")
        TelemetryCard(device)
        SectionLabel("配网帮助")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Text(
                "更换路由器或设备离线时，可以按该型号的配网步骤重新连接。",
                fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
            )
            Spacer(Modifier.height(8.dp))
            SecondaryPillButton("查看「${kindLabel(device.kind)}」配网方法", null, Modifier.fillMaxWidth()) {
                state.wizardKind = device.kind
                state.showKindChooser = false
            }
        }
    }
}

@Composable
private fun IdentityCard(device: ZDevice) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(L2).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(16.dp))
                    .background(if (device.online) MaterialTheme.colorScheme.primaryContainer else L3),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    iconForDevice(device.kind), contentDescription = null,
                    tint = if (device.online) MaterialTheme.colorScheme.primary else OnSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(kindLabel(device.kind), fontSize = 12.sp, color = OnSurfaceVariant)
            }
            StatusPill(if (device.online) "在线" else "离线", if (device.online) StatusOnline else OnSurfaceVariant)
        }
        Spacer(Modifier.height(14.dp))
        KeyValue("型号", kindLabel(device.kind))
        KeyValue("MAC 地址", device.mac)
        KeyValue("IP 地址", device.ip ?: "--")
        KeyValue("固件版本", cleanText(device.firmware)?.let { "v$it" } ?: "--")
    }
}

@Composable
private fun SocketCard(state: AppState, device: ZDevice) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(12.dp)) {
        val count = when (device.kind) {
            "zTC1" -> 4
            "zDC1" -> 2
            else -> 1
        }
        (0 until count).forEach { i ->
            val on = device.telemetry.optBoolean("plug_$i.on")
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(if (on) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else L3)
                    .clickable {
                        state.sendCommand(
                            device.mac,
                            JSONObject().put("type", "plug").put("index", i).put("on", !on),
                        )
                    }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Power, contentDescription = null,
                    tint = if (on) MaterialTheme.colorScheme.primary else OnSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(10.dp))
                Text("插口 ${i + 1}", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = OnSurface)
                Box(
                    Modifier.width(48.dp).height(28.dp).clip(RoundedCornerShape(999.dp))
                        .background(if (on) MaterialTheme.colorScheme.primary else L4),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (on) "开" else "关",
                        fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        color = if (on) MaterialTheme.colorScheme.onPrimary else OnSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun PowerSafetyCard(device: ZDevice) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
        val power = asDouble(device.telemetry.opt("power"))
        val voltage = asDouble(device.telemetry.opt("voltage"))
        val current = asDouble(device.telemetry.opt("current"))
        val energy = asDouble(device.telemetry.opt("energy"))
        val lnReverse = asDouble(device.telemetry.opt("alarm_ln_reverse"))?.toInt() == 1
        val noGround = asDouble(device.telemetry.opt("alarm_no_ground"))?.toInt() == 1
        KeyValue("实时功率", power?.let { "${it.roundTo(1)} W" } ?: "--")
        KeyValue("电压", voltage?.let { "${it.roundTo(1)} V" } ?: "--")
        KeyValue("电流", current?.let { "${it.roundTo(2)} A" } ?: "--")
        KeyValue("累计电量", energy?.let { "${it.roundTo(1)} Wh" } ?: "--")
        KeyValue("零火接反", if (lnReverse) "异常" else "正常")
        KeyValue("缺地线", if (noGround) "异常" else "正常")
    }
}

@Composable
private fun AirQualityCard(device: ZDevice) {
    val self = listOf(device)
    val pm25 = telemetryOf(self, "pm25")
    val hcho = telemetryOf(self, "hcho")
    val temp = telemetryOf(self, "temperature")
    val humidity = telemetryOf(self, "humidity")
    val airTiles = listOf(
        MetricTile("PM2.5", pm25?.let { "${it.roundTo(0)}" }, "µg/m³", "实时上报", Icons.Rounded.Air, pm25Level(pm25)),
        MetricTile("甲醛", hcho?.let { "${it.roundTo(2)}" }, "mg/m³", "实时上报", Icons.Rounded.Air, hchoLevel(hcho)),
        MetricTile("温度", temp?.let { "${it.roundTo(1)}" }, "°C", "实时上报", Icons.Rounded.DeviceThermostat, null),
        MetricTile("相对湿度", humidity?.let { "${it.roundTo(0)}" }, "%", "实时上报", Icons.Rounded.WaterDrop, null),
    )
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(L2).padding(10.dp)) {
        airTiles.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { tile -> MetricTileCard(tile, Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun BrightnessCard(state: AppState, device: ZDevice) {
    SectionLabel("亮度调节")
    var level by remember(device.mac) { mutableIntStateOf(asDouble(device.telemetry.opt("brightness"))?.toInt() ?: 3) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(16.dp)) {
        Text("显示亮度 · $level 档", fontSize = 14.sp, color = OnSurface)
        Slider(
            value = level.toFloat(),
            onValueChange = { level = it.roundToInt() },
            onValueChangeFinished = {
                state.sendCommand(device.mac, JSONObject().put("type", "brightness").put("level", level))
            },
            valueRange = 0f..4f,
            steps = 3,
        )
    }
}

@Composable
private fun IntervalCard(state: AppState, device: ZDevice) {
    SectionLabel("传感器上报")
    var intervalText by remember(device.mac) {
        mutableStateOf(cleanText(device.telemetry.optString("interval")) ?: "5")
    }
    val intervalSeconds = intervalText.toIntOrNull()
    val intervalValid = intervalSeconds != null && intervalSeconds in 1..3600
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(16.dp)) {
        Text("上报间隔 · ${intervalSeconds?.toString() ?: "--"} 秒", fontSize = 14.sp, color = OnSurface)
        Spacer(Modifier.height(4.dp))
        Text(
            "默认每 5 秒上报一次传感器数据；适当调大可降低传感器损耗与流量（范围 1~3600 秒）。",
            fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            intervalText,
            { value -> intervalText = value.filter { it.isDigit() }.take(4) },
            label = { Text("上报间隔（秒）", fontSize = 12.sp) },
            singleLine = true,
            isError = !intervalValid,
            modifier = Modifier.fillMaxWidth(),
        )
        if (!intervalValid) {
            Spacer(Modifier.height(4.dp))
            Text("请输入 1~3600 之间的整数", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(8.dp))
        PillButton("应用上报间隔", false, null) {
            val seconds = intervalSeconds ?: return@PillButton
            if (seconds in 1..3600) {
                state.sendCommand(device.mac, JSONObject().put("type", "interval").put("seconds", seconds))
            }
        }
    }
}

@Composable
private fun FanCard(state: AppState, device: ZDevice) {
    var fan by remember(device.mac) { mutableIntStateOf(asDouble(device.telemetry.opt("fan"))?.toInt() ?: 2) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (0..3).forEach { i ->
            FilterChip(
                selected = fan == i,
                onClick = {
                    fan = i
                    state.sendCommand(device.mac, JSONObject().put("type", "fan").put("level", i))
                },
                label = { Text("$i 档", fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = L4, containerColor = L3),
                border = null,
            )
        }
    }
}

@Composable
private fun FirmwareCard(state: AppState, device: ZDevice, onPickFirmware: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
        val activated = device.telemetry.opt("lock") == true || device.telemetry.optString("lock") == "true"
        // zTC1 (v0.10.3+) and zA1 use the `lock` activation code; other models need none.
        val needsActivation = device.kind.equals("zTC1", ignoreCase = true) || device.kind.equals("zA1", ignoreCase = true)
        val firmware = cleanText(device.telemetry.optString("version")) ?: cleanText(device.firmware)
        val progress = asDouble(device.telemetry.opt("ota_progress"))?.toInt()
        if (needsActivation) {
            KeyValue(
                "激活状态",
                if (activated) "已激活" else if (device.kind == "zTC1") "未激活（插口不可用）" else "未激活（功能受限）",
            )
        }
        KeyValue("固件版本", firmware?.let { "v$it" } ?: "--")
        if (progress != null) {
            Spacer(Modifier.height(4.dp))
            Text("OTA 进度 · $progress%", fontSize = 12.sp, color = OnSurfaceVariant)
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = L4,
            )
        }
        if (needsActivation && !activated) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                state.activationCode,
                { state.activationCode = it },
                label = { Text("激活码（作者自助获取）", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            PillButton("提交激活", state.deviceBusy, null) {
                state.deviceBusy = true
                state.scope.launch {
                    state.deviceMessage = withContext(Dispatchers.IO) {
                        runCatching {
                            RustBridge.activate(device.mac, state.activationCode)
                            RustBridge.queryLock(device.mac)
                            "激活码已提交，等待设备确认"
                        }.getOrElse { "激活失败：${friendlyNativeError(it.message ?: "未知错误")}" }
                    }
                    state.deviceBusy = false
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("本地固件 OTA", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = OnSurface)
        Spacer(Modifier.height(4.dp))
        Text(
            if (device.kind == "zM1") {
                "选择手机里的 zM1 固件（*.ota.bin，约 600KB）。App 会在本机 Wi-Fi 提供下载地址并下发给设备，升级期间请保持本页在前台。"
            } else {
                "选择手机里的 .bin 固件，App 会在本机 Wi-Fi 提供下载地址并下发给设备，无需外部固件服务器。"
            },
            fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
        )
        Spacer(Modifier.height(6.dp))
        KeyValue("已选固件", state.firmwareServer?.let { "${it.fileName}（${it.sizeBytes / 1024} KB）" } ?: "未选择")
        Spacer(Modifier.height(6.dp))
        PillButton(if (state.firmwareBusy) "准备中..." else "选择本地固件 (.bin)", state.firmwareBusy, null, onClick = onPickFirmware)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            state.otaUrl,
            { state.otaUrl = it },
            label = { Text("固件直链（选择本地固件后自动填入）", fontSize = 12.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("开始升级", state.deviceBusy, null) {
                val url = state.otaUrl
                if (url.isBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
                    state.deviceMessage = "请先选择本地 .bin 固件，或填写有效的 http(s) 固件直链"
                } else {
                    state.deviceBusy = true
                    state.scope.launch {
                        state.deviceMessage = withContext(Dispatchers.IO) {
                            runCatching {
                                RustBridge.startOta(device.mac, url)
                                "OTA 已下发：$url\n等待设备下载并上报进度，期间请保持 App 前台与 Wi-Fi 连接"
                            }.getOrElse { "OTA 下发失败：${friendlyNativeError(it.message ?: "未知错误")}" }
                        }
                        state.deviceBusy = false
                    }
                }
            }
            SecondaryPillButton("刷新状态", Icons.Rounded.Refresh) {
                state.deviceBusy = true
                state.scope.launch {
                    state.deviceMessage = withContext(Dispatchers.IO) {
                        runCatching {
                            RustBridge.queryVersion(device.mac)
                            RustBridge.queryLock(device.mac)
                            "已发送版本与激活状态查询，等待设备上报"
                        }.getOrElse { "查询失败：${friendlyNativeError(it.message ?: "未知错误")}" }
                    }
                    state.deviceBusy = false
                }
            }
        }
        if (state.deviceMessage.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(state.deviceMessage, fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun TelemetryCard(device: ZDevice) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
        val keys = device.telemetry.keys().asSequence().toList().sorted()
        if (keys.isEmpty()) {
            Text("暂无遥测字段", fontSize = 13.sp, color = OnSurfaceVariant)
        } else {
            keys.forEach { key ->
                KeyValue(telemetryLabel(key), formatTelemetry(key, device.telemetry.opt(key)))
            }
        }
    }
}
