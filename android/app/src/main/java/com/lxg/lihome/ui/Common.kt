package com.lxg.lihome.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeviceThermostat
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Power
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Scale
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.core.ZDevice
import com.lxg.lihome.ui.theme.L2
import com.lxg.lihome.ui.theme.L3
import com.lxg.lihome.ui.theme.L4
import com.lxg.lihome.ui.theme.OnSurface
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import com.lxg.lihome.ui.theme.StatusGood
import com.lxg.lihome.ui.theme.StatusModerate
import com.lxg.lihome.ui.theme.StatusOnline
import com.lxg.lihome.ui.theme.StatusPoor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// Metrics / air quality helpers
// ---------------------------------------------------------------------------

internal data class MetricCfg(
    val field: String,
    val label: String,
    val unit: String,
    val decimals: Int,
    val preferredKind: String? = null,
)

internal val metrics = listOf(
    MetricCfg("temperature", "温度", "°C", 1),
    MetricCfg("humidity", "湿度", "%", 0),
    MetricCfg("pm25", "PM2.5", "µg/m³", 0, "zM1"),
    MetricCfg("hcho", "甲醛", "mg/m³", 2, "zM1"),
    MetricCfg("weight", "体重", "kg", 1, "zS7"),
    MetricCfg("power", "功率", "W", 1),
)

internal val ranges = listOf("24h" to "24 小时", "7d" to "7 天", "30d" to "30 天")

internal data class AirLevel(val label: String, val color: Color)

/** GB 3095 / HJ 633 PM2.5 24h breakpoint bands, used for card status accents. */
internal fun pm25Level(value: Double?): AirLevel? = when {
    value == null -> null
    value <= 35.0 -> AirLevel("优", StatusGood)
    value <= 75.0 -> AirLevel("良", StatusModerate)
    else -> AirLevel("偏高", StatusPoor)
}

/** GB/T 18883-2022 indoor formaldehyde guideline: 0.08 mg/m³. */
internal fun hchoLevel(value: Double?): AirLevel? = when {
    value == null -> null
    value <= 0.08 -> AirLevel("正常", StatusGood)
    value <= 0.12 -> AirLevel("偏高", StatusModerate)
    else -> AirLevel("超标", StatusPoor)
}

// ---------------------------------------------------------------------------
// Device kind labels (protocol code -> Chinese display name / icon / doc link)
// ---------------------------------------------------------------------------

internal fun kindLabel(kind: String): String = when (kind) {
    "zTC1" -> "斐讯智能排插 TC1"
    "zDC1" -> "斐讯智能排插 DC1"
    "zM1" -> "斐讯空气检测仪"
    "zA1" -> "斐讯空气净化器"
    "zS7" -> "斐讯体重秤"
    "zMOPS" -> "MOPS 智能插座"
    "zRGBW" -> "RGBW 彩灯"
    "ButtonMate" -> "按键伴侣"
    "zClock" -> "数码管时钟"
    "S3" -> "S3 智能排插"
    else -> kind
}

internal data class KindChoice(val code: String, val hint: String)

/** Models the Rust core understands, ordered as in the original SmartControl client. */
internal val kindChoices = listOf(
    KindChoice("zTC1", "智能排插 · 4 个插口"),
    KindChoice("zDC1", "智能排插 · 2 个插口"),
    KindChoice("zA1", "空气净化器 · 风速 / 激活码"),
    KindChoice("zM1", "空气检测仪 · PM2.5 / 甲醛 / 温湿度"),
    KindChoice("zS7", "体重秤 · 仅体重"),
    KindChoice("zClock", "数码管时钟 · 亮度"),
    KindChoice("zMOPS", "智能插座 · 单插口"),
    KindChoice("zRGBW", "RGBW 彩灯 · 亮度"),
    KindChoice("ButtonMate", "按键伴侣 · DIY 墙壁开关"),
    KindChoice("S3", "ESPHome 排插 · 用电与安全"),
)

internal fun kindDocUrl(kind: String): String = when (kind) {
    "zTC1" -> "https://github.com/a2633063/zTC1"
    "zDC1" -> "https://github.com/a2633063/zDC1"
    "zA1" -> "https://github.com/a2633063/zA1"
    "zM1" -> "https://github.com/a2633063/zM1"
    "zS7" -> "https://github.com/a2633063/zS7"
    "zClock" -> "https://github.com/a2633063/zClock"
    "zMOPS" -> "https://github.com/a2633063/zMOPS"
    "zRGBW" -> "https://github.com/a2633063/zRGBW"
    "ButtonMate" -> "https://github.com/a2633063/SmartControl_ButtonMate_ESP8266"
    "S3" -> "https://esphome.io/"
    else -> "https://github.com/a2633063/SmartControl_Android_MQTT"
}

internal fun iconForDevice(kind: String): ImageVector = when (kind) {
    "zM1" -> Icons.Rounded.Air
    "zTC1", "zDC1", "S3", "zMOPS" -> Icons.Rounded.Power
    "zA1" -> Icons.Rounded.WaterDrop
    "zS7" -> Icons.Rounded.Scale
    "zTH1" -> Icons.Rounded.DeviceThermostat
    "zClock" -> Icons.Rounded.Schedule
    "zRGBW" -> Icons.Rounded.Lightbulb
    "ButtonMate" -> Icons.Rounded.Sensors
    else -> Icons.Rounded.Devices
}

internal fun deviceHighlight(d: ZDevice): String = when {
    d.kind == "zM1" -> listOfNotNull(
        telemetryOf(listOf(d), "pm25")?.let { "PM2.5 ${it.roundTo(0)}" },
        telemetryOf(listOf(d), "hcho")?.let { "甲醛 ${it.roundTo(2)}" },
    ).joinToString(" · ").ifBlank { d.summary }
    d.kind == "S3" || d.kind == "zTC1" || d.kind == "zDC1" || d.kind == "zMOPS" -> telemetryOf(listOf(d), "power")
        ?.let { "功率 ${it.roundTo(1)} W" } ?: d.summary
    d.kind == "zA1" -> telemetryOf(listOf(d), "fan")?.let { "风速 ${it.roundTo(0)} 档" } ?: d.summary
    d.kind == "zS7" -> telemetryOf(listOf(d), "weight")?.let { "体重 ${it.roundTo(1)} kg" } ?: d.summary
    else -> d.summary
}

// ---------------------------------------------------------------------------
// Telemetry labels & formatting (user view; raw JSON lives in developer mode)
// ---------------------------------------------------------------------------

internal fun telemetryLabel(key: String): String {
    if (key.startsWith("plug_") && key.endsWith(".on")) {
        val idx = key.removePrefix("plug_").removeSuffix(".on").toIntOrNull()
        return if (idx != null) "插口 ${idx + 1}" else key
    }
    return when (key) {
        "temperature" -> "温度"
        "humidity" -> "相对湿度"
        "pm25" -> "PM2.5"
        "hcho" -> "甲醛"
        "power" -> "功率"
        "voltage" -> "电压"
        "current" -> "电流"
        "energy" -> "累计电量"
        "weight" -> "体重"
        "fan" -> "风速"
        "brightness" -> "亮度"
        "interval" -> "上报间隔"
        "ota_progress" -> "OTA 进度"
        "lock" -> "激活状态"
        "total_time" -> "累计运行"
        "ssid" -> "Wi-Fi 名称"
        "version" -> "固件版本"
        "name" -> "设备名称"
        "alarm_ln_reverse" -> "零火接反"
        "alarm_no_ground" -> "缺地线"
        "child_lock" -> "童锁"
        "led_lock" -> "指示灯锁定"
        "power_calibration" -> "功率校准"
        "ip" -> "IP 地址"
        "rssi" -> "信号强度"
        else -> key
    }
}

internal fun formatTelemetry(key: String, value: Any?): String {
    val num = asDouble(value)
    if (key.startsWith("plug_") && key.endsWith(".on")) {
        return if (num?.toInt() == 1) "开启" else "关闭"
    }
    return when (key) {
        "temperature" -> num?.let { "${it.roundTo(1)} °C" } ?: "--"
        "humidity" -> num?.let { "${it.roundTo(0)} %" } ?: "--"
        "pm25" -> num?.let { "${it.roundTo(0)} µg/m³" } ?: "--"
        "hcho" -> num?.let { "${it.roundTo(2)} mg/m³" } ?: "--"
        "power" -> num?.let { "${it.roundTo(1)} W" } ?: "--"
        "voltage" -> num?.let { "${it.roundTo(1)} V" } ?: "--"
        "current" -> num?.let { "${it.roundTo(2)} A" } ?: "--"
        "energy" -> num?.let { "${it.roundTo(1)} Wh" } ?: "--"
        "weight" -> num?.let { "${it.roundTo(1)} kg" } ?: "--"
        "fan" -> num?.let { "${it.roundTo(0)} 档" } ?: "--"
        "brightness" -> num?.let { "${it.roundTo(0)} 档" } ?: "--"
        "interval" -> num?.let { "${it.roundTo(0)} 秒" } ?: "--"
        "ota_progress" -> num?.let { "${it.roundTo(0)}%" } ?: "--"
        "lock" -> if (value == true || value?.toString() == "true") "已激活" else "未激活"
        "alarm_ln_reverse", "alarm_no_ground" -> if (num?.toInt() == 1) "异常" else "正常"
        "child_lock", "led_lock" -> if (num?.toInt() == 1) "开启" else "关闭"
        else -> cleanText(value?.toString()) ?: "--"
    }
}

// ---------------------------------------------------------------------------
// Time / parsing / errors
// ---------------------------------------------------------------------------

data class FeedRow(val time: String, val source: String, val value: String, val detail: String)

data class LogEntry(val time: String, val tag: String, val detail: String)

internal fun nowTime(): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

internal fun shortTime(ts: Long): String =
    SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date(ts * 1000))

internal fun asDouble(value: Any?): Double? = when (value) {
    is Number -> value.toDouble()
    is String -> value.toDoubleOrNull()
    else -> null
}

/** org.json's optString turns JSON null into the literal "null"; treat it as absent. */
internal fun cleanText(value: String?): String? =
    value?.trim()?.takeIf {
        it.isNotEmpty() && !it.equals("null", ignoreCase = true) && !it.equals("none", ignoreCase = true)
    }

internal fun friendlyNativeError(error: String): String = when {
    error.contains("ota_url must be") -> "固件直链格式不正确：需 http(s) 开头，不含 @ 或空格"
    error.contains("activation code must be") -> "激活码格式不正确：1~64 字符且不含控制字符"
    error.contains("nativeInit() has not been called") -> "原生核心尚未初始化，请重启应用"
    error.contains("no transport attached") -> "当前没有可用的传输通道（UDP / MQTT 均未就绪）"
    error.contains("not on query whitelist") -> "该查询字段不在白名单内"
    else -> error
}

internal fun telemetryOf(devices: List<ZDevice>, field: String, kind: String? = null): Double? {
    val candidates = if (kind == null) devices else devices.filter { it.kind == kind }
    for (d in candidates) {
        asDouble(d.telemetry.opt(field))?.let { return it }
    }
    return null
}

internal fun macForField(devices: List<ZDevice>, cfg: MetricCfg): String? {
    val preferred = if (cfg.preferredKind == null) devices else devices.filter { it.kind == cfg.preferredKind }
    return (preferred + devices).firstOrNull { it.telemetry.has(cfg.field) }?.mac
        ?: devices.firstOrNull()?.mac
}

// ---------------------------------------------------------------------------
// Small shared composables
// ---------------------------------------------------------------------------

@Composable
internal fun SectionLabel(text: String, tag: String = "") {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = OnSurface)
        if (tag.isNotBlank()) {
            Spacer(Modifier.size(8.dp))
            Text(tag, fontSize = 11.sp, color = OnSurfaceVariant)
        }
    }
}

@Composable
internal fun KeyValue(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, fontSize = 12.sp, color = OnSurfaceVariant)
        Spacer(Modifier.size(12.dp))
        Text(
            value,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = OnSurface,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
internal fun StatusPill(text: String, color: Color, filled: Boolean = false) {
    Box(
        Modifier.clip(RoundedCornerShape(999.dp))
            .background(if (filled) color else color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = if (filled) Color.White else color,
        )
    }
}

@Composable
internal fun PillButton(
    text: String,
    loading: Boolean,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(6.dp))
        }
        Text(if (loading) "处理中..." else text, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
internal fun SecondaryPillButton(
    text: String,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(6.dp))
        }
        Text(text, fontSize = 13.sp, maxLines = 1)
    }
}

/** Refresh / error feedback banner shared by the overview and device tabs. */
@Composable
internal fun StatusBanner(status: String) {
    if (status.startsWith("已刷新") || status.startsWith("刷新中") || status.startsWith("刷新失败")) {
        val failed = status.startsWith("刷新失败")
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (failed) StatusPoor.copy(alpha = 0.12f) else L2)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Refresh, contentDescription = null,
                tint = if (failed) StatusPoor else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(status, fontSize = 11.sp, color = OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun EmptyState(icon: ImageVector, title: String, detail: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(L2).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(L3),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = OnSurfaceVariant, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = OnSurface)
        Spacer(Modifier.height(4.dp))
        Text(detail, fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp)
    }
}

// ---------------------------------------------------------------------------
// Clipboard / browser helpers
// ---------------------------------------------------------------------------

internal fun copyToClipboard(context: Context, label: String, text: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

internal fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

@Composable
internal fun rememberClipboard(): ClipboardManager {
    val context = LocalContext.current
    return remember(context) { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
}
