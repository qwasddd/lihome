package com.lxg.lihome.ui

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeviceThermostat
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Scale
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.ui.theme.L2
import com.lxg.lihome.ui.theme.L3
import com.lxg.lihome.ui.theme.OnSurface
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import com.lxg.lihome.ui.theme.StatusOnline
import com.lxg.lihome.ui.theme.StatusPoor
import kotlin.math.roundToInt

@Composable
internal fun OverviewTab(state: AppState) {
    val devices = state.devices
    val cfg = metrics.first { it.field == state.metricKey }
    val online = devices.count { it.online }
    val pm25 = telemetryOf(devices, "pm25")
    val hcho = telemetryOf(devices, "hcho")
    val temp = telemetryOf(devices, "temperature")
    val humidity = telemetryOf(devices, "humidity")
    val power = telemetryOf(devices, "power")
    val airLevel = pm25Level(pm25)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Explicit refresh feedback (pull-to-refresh / top-bar action) stays visible until the next action.
        StatusBanner(state.status)

        // Whole-home environment hero (Mi Home v11 / Home Assistant summary card).
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF24344F), Color(0xFF2E5C77))))
                .padding(18.dp),
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Home, contentDescription = null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(17.dp))
                    Spacer(Modifier.size(7.dp))
                    Text("我的家", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp)).background(Color.White.copy(alpha = 0.18f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("$online 台在线", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color.White)
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Column {
                        Text("室内 PM2.5", fontSize = 12.sp, color = Color.White.copy(alpha = 0.72f))
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(pm25?.roundTo(0)?.toString() ?: "--", fontSize = 40.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Spacer(Modifier.size(5.dp))
                            Text("µg/m³", fontSize = 12.sp, color = Color.White.copy(alpha = 0.72f), modifier = Modifier.padding(bottom = 6.dp))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (airLevel != null) {
                        Column(horizontalAlignment = Alignment.End) {
                            Box(
                                Modifier.clip(RoundedCornerShape(999.dp)).background(airLevel.color)
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text("空气质量 ${airLevel.label}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(hchoLevel(hcho)?.let { "甲醛${it.label}" } ?: "实时上报", fontSize = 10.sp, color = Color.White.copy(alpha = 0.65f))
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    HeroMini("温度", temp?.let { "${it.roundTo(1)}°C" } ?: "--")
                    HeroMini("湿度", humidity?.let { "${it.roundTo(0)}%" } ?: "--")
                    HeroMini("甲醛", hcho?.let { "${it.roundTo(2)} mg/m³" } ?: "--")
                }
            }
        }

        // Glanceable status capsules (Home Assistant mobile summaries).
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusCapsule(
                Icons.Rounded.Devices,
                "$online 台在线",
                if (online > 0) StatusOnline else OnSurfaceVariant.copy(alpha = 0.45f),
            )
            StatusCapsule(Icons.Rounded.DeviceThermostat, temp?.let { "${it.roundTo(1)}°C" } ?: "温度 --", null)
            StatusCapsule(Icons.Rounded.WaterDrop, humidity?.let { "${it.roundTo(0)}%" } ?: "湿度 --", null)
            StatusCapsule(Icons.Rounded.Air, hcho?.let { "甲醛 ${it.roundTo(2)}" } ?: "甲醛 --", hchoLevel(hcho)?.color)
            StatusCapsule(Icons.Rounded.Bolt, power?.let { "${it.roundTo(1)} W" } ?: "功率 --", null)
        }

        SectionLabel("常用设备", "点击快捷控制")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(L2).padding(10.dp)) {
            if (devices.isEmpty()) {
                Text("尚无设备，前往「设备」页扫描发现或添加", fontSize = 13.sp, color = OnSurfaceVariant, modifier = Modifier.padding(10.dp))
            } else {
                devices.take(4).forEach { d ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(L3)
                            .clickable { state.detailMac = d.mac; state.tab = 1 }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(42.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (d.online) 1f else 0.45f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                iconForDevice(d.kind), contentDescription = null,
                                tint = if (d.online) MaterialTheme.colorScheme.primary else OnSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(d.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.size(6.dp))
                                Box(Modifier.size(6.dp).clip(CircleShape).background(if (d.online) StatusOnline else OnSurfaceVariant.copy(alpha = 0.45f)))
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(deviceHighlight(d), fontSize = 11.sp, color = OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(if (d.online) "在线" else "离线", fontSize = 11.sp, color = if (d.online) StatusOnline else OnSurfaceVariant)
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OnSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }

        SectionLabel("实时数据", "设备遥测聚合")
        val tiles = listOf(
            MetricTile("室内温度", temp?.let { "${it.roundTo(1)}" }, "°C", "斐讯空气检测仪 / zTH1", Icons.Rounded.DeviceThermostat, null),
            MetricTile("相对湿度", humidity?.let { "${it.roundTo(0)}" }, "%", "斐讯空气检测仪 / zTH1", Icons.Rounded.WaterDrop, null),
            MetricTile("PM2.5", pm25?.let { "${it.roundTo(0)}" }, "µg/m³", "斐讯空气检测仪", Icons.Rounded.Air, airLevel),
            MetricTile("甲醛", hcho?.let { "${it.roundTo(2)}" }, "mg/m³", "斐讯空气检测仪", Icons.Rounded.Air, hchoLevel(hcho)),
            MetricTile("总功率", power?.let { "${it.roundTo(1)}" }, "W", "排插 / S3", Icons.Rounded.Bolt, null),
            MetricTile("最近体重", telemetryOf(devices, "weight", "zS7")?.let { "${it.roundTo(1)}" }, "kg", "斐讯体重秤", Icons.Rounded.Scale, null),
        )
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(L2).padding(10.dp)) {
            tiles.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { tile ->
                        MetricTileCard(tile, Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }

        SectionLabel("历史趋势", "可交互数据点")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(L2).padding(14.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                metrics.forEach { m ->
                    FilterChip(
                        selected = state.metricKey == m.field,
                        onClick = { state.metricKey = m.field; state.reloadHistory() },
                        label = { Text(m.label, fontSize = 12.sp) },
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
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ranges.forEach { (code, label) ->
                    FilterChip(
                        selected = state.rangeKey == code,
                        onClick = { state.rangeKey = code; state.reloadHistory() },
                        label = { Text(label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            containerColor = L3,
                            labelColor = OnSurfaceVariant,
                        ),
                        border = null,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            val points = state.points
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(L3).padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text(cfg.label, fontSize = 12.sp, color = OnSurfaceVariant)
                        Text(
                            points.lastOrNull()?.let { "${it.v.roundTo(cfg.decimals)} ${cfg.unit}" } ?: "--",
                            fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = OnSurface,
                        )
                    }
                    val delta = if (points.size >= 2) points.last().v - points.first().v else 0.0
                    val deltaColor = when (cfg.field) {
                        "pm25", "hcho" -> if (delta > 0) StatusPoor else com.lxg.lihome.ui.theme.StatusGood
                        else -> OnSurfaceVariant
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp))
                            .background(deltaColor.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            "${if (delta >= 0) "↑ +" else "↓ "}${delta.roundTo(cfg.decimals)} ${cfg.unit}",
                            fontSize = 12.sp, fontWeight = FontWeight.Medium, color = deltaColor,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                TrendChart(points, cfg.unit, cfg.decimals) { shortTime(it) }
                ChartStats(points, cfg.unit, cfg.decimals)
            }
        }

        SectionLabel("设备动态", "最近上报流水")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(L2).padding(12.dp)) {
            if (state.feed.isEmpty()) {
                Text("等待设备上报...", fontSize = 13.sp, color = OnSurfaceVariant, modifier = Modifier.padding(8.dp))
            } else {
                state.feed.take(6).forEach { row ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(L3)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(row.source, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(row.value, fontSize = 11.sp, color = OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.size(8.dp))
                        Text(row.time, fontSize = 11.sp, color = OnSurfaceVariant)
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun HeroMini(label: String, value: String) {
    Column {
        Text(label, fontSize = 10.sp, color = Color.White.copy(alpha = 0.62f))
        Spacer(Modifier.height(2.dp))
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
}

@Composable
private fun StatusCapsule(icon: ImageVector, text: String, dotColor: Color?) {
    Row(
        Modifier.clip(RoundedCornerShape(999.dp)).background(L2)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.size(6.dp))
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = OnSurface)
        if (dotColor != null) {
            Spacer(Modifier.size(6.dp))
            Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
        }
    }
}

internal data class MetricTile(
    val label: String,
    val value: String?,
    val unit: String,
    val source: String,
    val icon: ImageVector,
    val level: AirLevel? = null,
)

@Composable
internal fun MetricTileCard(tile: MetricTile, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(L3).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                tile.icon, contentDescription = null,
                tint = tile.level?.color ?: MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.size(5.dp))
            Text(tile.label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = OnSurfaceVariant, maxLines = 1)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(tile.value ?: "--", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = OnSurface, maxLines = 1)
            Spacer(Modifier.size(4.dp))
            Text(tile.unit, fontSize = 11.sp, color = OnSurfaceVariant, modifier = Modifier.padding(bottom = 3.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(tile.source, fontSize = 10.sp, color = OnSurfaceVariant.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (tile.level != null) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(tile.level.color.copy(alpha = 0.2f))) {
                Box(Modifier.fillMaxWidth(0.72f).height(3.dp).clip(CircleShape).background(tile.level.color))
            }
        }
    }
}
