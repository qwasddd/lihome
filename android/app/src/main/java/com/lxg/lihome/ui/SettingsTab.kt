package com.lxg.lihome.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.ui.theme.Accent
import com.lxg.lihome.ui.theme.L2
import com.lxg.lihome.ui.theme.L3
import com.lxg.lihome.ui.theme.OnSurface
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import com.lxg.lihome.ui.theme.ThemeMode

@Composable
internal fun SettingsTab(state: AppState) {
    var showResetDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val pkg = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    }
    val versionName = pkg?.versionName ?: "0.1.0"
    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        pkg?.longVersionCode ?: 1L
    } else {
        @Suppress("DEPRECATION")
        (pkg?.versionCode ?: 1).toLong()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionLabel("外观", "即时生效")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Text("强调色", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = OnSurface)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Accent.entries.forEach { a ->
                    AccentDot(a, selected = state.accent == a) { state.updateAccent(a) }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("深色模式", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = OnSurface)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.themeMode == mode,
                        onClick = { state.updateThemeMode(mode) },
                        label = { Text(mode.label, fontSize = 12.sp) },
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
            Text(
                "点选立即生效并记住选择，作用于按钮、选中态、开关、进度条与趋势图。",
                fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
            )
        }

        SectionLabel("网络与连接", "当前状态")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            KeyValue("局域网 UDP", "监听中 · 10181 / 10182")
            KeyValue(
                "MQTT 服务器",
                when {
                    state.mqttConnecting -> "连接中…"
                    state.mqttConnected -> "${state.mqttUri.trim()}:${state.mqttPort}"
                    state.mqttError != null -> "连接失败"
                    else -> "未配置"
                },
            )
            KeyValue("设备侧同步", if (state.mqttSyncNote.startsWith("已同步")) "已同步" else "未同步")
            Spacer(Modifier.height(8.dp))
            SecondaryPillButton("前往连接设置", Icons.Rounded.Cloud, Modifier.fillMaxWidth()) {
                state.tab = 2
            }
        }

        SectionLabel("数据与存储")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            KeyValue("历史数据库", "zcontrol.db · ${state.formattedDbSize()}")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryPillButton("清理 30 天前历史", null, Modifier.weight(1f)) {
                    state.pruneHistory(30)
                }
                SecondaryPillButton("重置界面偏好", null, Modifier.weight(1f)) {
                    showResetDialog = true
                }
            }
        }

        SectionLabel("高级", "故障排查")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("开发者模式", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = OnSurface)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "显示原始数据、指令调试与网络自检，用于排查设备故障。",
                        fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 17.sp,
                    )
                }
                Spacer(Modifier.size(12.dp))
                Switch(
                    checked = state.devMode,
                    onCheckedChange = { state.updateDevMode(it) },
                )
            }
            if (state.devMode) {
                Spacer(Modifier.height(12.dp))
                SecondaryPillButton("进入开发者模式", Icons.Rounded.ChevronRight, Modifier.fillMaxWidth()) {
                    state.showDev = true
                }
            }
        }

        SectionLabel("关于")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            KeyValue("版本", "$versionName（$versionCode）")
            KeyValue("核心", "zcontrol-core 0.1.0（Rust）")
            KeyValue("界面", "Jetpack Compose · Material 3")
            KeyValue("历史存储", "SQLite · zcontrol.db")
            KeyValue("包名", context.packageName)
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("重置界面偏好？", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "将恢复默认强调色、深色模式改为跟随系统，并清除已保存的 MQTT 配置与开发者模式开关；不会删除设备与历史数据。",
                    fontSize = 13.sp, lineHeight = 19.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    state.resetPreferences()
                    showResetDialog = false
                }) { Text("重置", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun AccentDot(a: Accent, selected: Boolean, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Box(
            Modifier.size(46.dp).clip(CircleShape)
                .border(if (selected) 2.dp else 0.dp, MaterialTheme.colorScheme.primary, CircleShape)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(a.primary),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = "已选中",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            a.label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else OnSurfaceVariant,
        )
    }
}
