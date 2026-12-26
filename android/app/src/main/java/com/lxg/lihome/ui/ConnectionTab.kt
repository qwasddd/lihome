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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.ui.theme.L2
import com.lxg.lihome.ui.theme.L3
import com.lxg.lihome.ui.theme.L4
import com.lxg.lihome.ui.theme.OnSurface
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import com.lxg.lihome.ui.theme.StatusModerate
import com.lxg.lihome.ui.theme.StatusOnline
import com.lxg.lihome.ui.theme.StatusPoor

@Composable
internal fun ConnectionTab(state: AppState) {
    var showAuth by remember { mutableStateOf(state.mqttUser.isNotEmpty() || state.mqttPass.isNotEmpty()) }
    var showPassword by remember { mutableStateOf(false) }

    val mqttPill: Pair<String, Color> = when {
        state.mqttConnecting -> "连接中…" to StatusModerate
        state.mqttConnected -> "已连接" to StatusOnline
        state.mqttError != null -> "连接失败" to StatusPoor
        else -> "未配置" to OnSurfaceVariant
    }
    val mqttSub = when {
        state.mqttConnecting -> "正在连接 ${state.mqttUri.trim()}:${state.mqttPort} …"
        state.mqttConnected -> "${state.mqttUri.trim()}:${state.mqttPort} · 下行指令经 MQTT 发布"
        state.mqttError != null -> state.mqttError.orEmpty()
        else -> "填写下方服务器信息后点击「连接」"
    }
    val synced = state.mqttSyncNote.startsWith("已同步")
    val syncPill = when {
        state.mqttSyncing -> "同步中…" to StatusModerate
        synced -> "已同步" to StatusOnline
        state.mqttSyncNote.startsWith("同步失败") -> "同步失败" to StatusPoor
        else -> "未同步" to OnSurfaceVariant
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionLabel("连接状态", "实时")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            StatusRow(
                Icons.Rounded.Wifi,
                "局域网 UDP",
                "监听中",
                StatusOnline,
                "端口 10181 收 / 10182 发 · 广播发现设备",
            )
            RowDivider()
            StatusRow(Icons.Rounded.Cloud, "MQTT 服务器", mqttPill.first, mqttPill.second, mqttSub)
            RowDivider()
            StatusRow(Icons.Rounded.Devices, "设备侧同步", syncPill.first, syncPill.second, state.mqttSyncNote)
        }

        SectionLabel("自建 MQTT 服务器", "可选")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.mqttUri,
                    onValueChange = { state.mqttUri = it; state.mqttError = null },
                    label = { Text("服务器地址", fontSize = 12.sp) },
                    placeholder = { Text("192.168.1.10", fontSize = 13.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                )
                OutlinedTextField(
                    value = state.mqttPort,
                    onValueChange = { value -> state.mqttPort = value.filter { it.isDigit() }.take(5); state.mqttError = null },
                    label = { Text("端口", fontSize = 12.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(96.dp),
                    shape = RoundedCornerShape(14.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { showAuth = !showAuth }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("高级认证（可选）", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = OnSurface, modifier = Modifier.weight(1f))
                Text(
                    if (showAuth) "收起" else "展开",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(
                    if (showAuth) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (showAuth) {
                OutlinedTextField(
                    value = state.mqttUser,
                    onValueChange = { state.mqttUser = it },
                    label = { Text("用户名（可选）", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = state.mqttPass,
                    onValueChange = { state.mqttPass = it },
                    label = { Text("密码（可选）", fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                )
            }
            if (state.mqttError != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "连接失败：${state.mqttError}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                    lineHeight = 18.sp,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    "连接",
                    state.mqttConnecting,
                    Icons.Rounded.Link,
                    Modifier.weight(1f),
                    onClick = state::connectMqtt,
                )
                SecondaryPillButton(
                    if (state.mqttSyncing) "同步中…" else "同步到设备",
                    Icons.Rounded.Cloud,
                    Modifier.weight(1f),
                    enabled = !state.mqttSyncing,
                    onClick = state::syncMqttToDevice,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "UDP 广播适合首次发现与配网；网络不稳定时建议改用自建 MQTT 服务器，连接后点「同步到设备」把服务器配置下发给设备（重启后生效）。",
                fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
            )
        }
    }
}

@Composable
private fun RowDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(L4))
}

@Composable
private fun StatusRow(icon: ImageVector, title: String, pill: String, color: Color, sub: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(L3),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = OnSurface)
            Spacer(Modifier.height(2.dp))
            Text(sub, fontSize = 11.sp, color = OnSurfaceVariant, lineHeight = 16.sp)
        }
        Spacer(Modifier.size(8.dp))
        StatusPill(pill, color)
    }
}
