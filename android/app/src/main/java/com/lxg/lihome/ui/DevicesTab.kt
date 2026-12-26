package com.lxg.lihome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.core.ProvisionGuide
import com.lxg.lihome.core.RustBridge
import com.lxg.lihome.core.ZDevice
import com.lxg.lihome.ui.theme.L2
import com.lxg.lihome.ui.theme.L3
import com.lxg.lihome.ui.theme.OnSurface
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import com.lxg.lihome.ui.theme.StatusOnline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun DevicesTab(state: AppState) {
    val devices = state.devices
    val online = devices.count { it.online }
    val query = state.search.trim()
    val filtered = devices.filter { d ->
        val matchQuery = query.isBlank() ||
            d.name.contains(query, true) ||
            kindLabel(d.kind).contains(query, true) ||
            d.kind.contains(query, true) ||
            d.mac.contains(query, true)
        val matchFilter = when (state.deviceFilter) {
            1 -> d.online
            2 -> !d.online
            else -> true
        }
        matchQuery && matchFilter
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header: device counts + primary actions (device list is the page's main content).
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("我的设备", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = OnSurface)
                        Spacer(Modifier.height(4.dp))
                        Text("共 ${devices.size} 台 · $online 台在线", fontSize = 12.sp, color = OnSurfaceVariant)
                    }
                    PillButton("扫描设备", state.scanning, Icons.Rounded.Search, onClick = state::triggerRefresh)
                }
                Spacer(Modifier.height(10.dp))
                SecondaryPillButton(
                    "添加设备",
                    Icons.Rounded.Add,
                    Modifier.fillMaxWidth(),
                    onClick = { state.showKindChooser = true },
                )
            }
        }
        if (state.status.startsWith("已刷新") || state.status.startsWith("刷新中") || state.status.startsWith("刷新失败")) {
            item { StatusBanner(state.status) }
        }
        item {
            OutlinedTextField(
                value = state.search,
                onValueChange = { state.search = it },
                placeholder = { Text("搜索名称、型号或 MAC", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (state.search.isNotEmpty()) {
                        IconButton(onClick = { state.search = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除搜索", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val filters = listOf(
                    Triple(0, "全部", devices.size),
                    Triple(1, "在线", online),
                    Triple(2, "离线", devices.size - online),
                )
                filters.forEach { (id, label, count) ->
                    FilterChip(
                        selected = state.deviceFilter == id,
                        onClick = { state.deviceFilter = id },
                        label = { Text("$label $count", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                            containerColor = L2,
                            labelColor = OnSurfaceVariant,
                        ),
                        border = null,
                    )
                }
            }
        }
        if (devices.isEmpty()) {
            item {
                EmptyState(
                    Icons.Rounded.Devices,
                    "还没有发现设备",
                    "确认手机与设备连接同一 2.4GHz Wi-Fi（关闭 AP 隔离），点击「扫描设备」；\n新设备可先点「添加设备」查看对应型号的配网步骤。",
                )
            }
        } else if (filtered.isEmpty()) {
            item {
                Text(
                    "没有匹配「$query」的设备",
                    fontSize = 13.sp,
                    color = OnSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
            }
        } else {
            items(filtered, key = { it.mac }) { d ->
                DeviceRow(d) { state.detailMac = d.mac }
            }
        }
        item { DevicesHelpCard(state) }
    }
}

@Composable
private fun DeviceRow(d: ZDevice, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(L2)
            .graphicsLayer(alpha = if (d.online) 1f else 0.72f)
            .clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                .background(if (d.online) MaterialTheme.colorScheme.primaryContainer else L3),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                iconForDevice(d.kind), contentDescription = null,
                tint = if (d.online) MaterialTheme.colorScheme.primary else OnSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(d.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(deviceHighlight(d), fontSize = 12.sp, color = OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                "${kindLabel(d.kind)} · ${d.ip ?: "MAC " + d.mac.takeLast(4)}",
                fontSize = 11.sp,
                color = OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.size(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            StatusPill(if (d.online) "在线" else "离线", if (d.online) StatusOnline else OnSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OnSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DevicesHelpCard(state: AppState) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(L2)) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text("添加设备遇到问题？", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = OnSurface)
                Text("查看各型号配网方法与刷写说明", fontSize = 11.sp, color = OnSurfaceVariant)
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
                Text(
                    "• 手机与设备需连接同一个 2.4GHz Wi-Fi，并关闭路由器的 AP 隔离。\n" +
                        "• 不同型号进入配网模式的按键时长和热点名称不同，在「添加设备」里选择型号即可查看对应步骤。\n" +
                        "• 扫描不到设备时，可先在路由器管理页确认设备已上线，再重新扫描。",
                    fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 19.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryPillButton("各型号添加方法", null, Modifier.weight(1f)) {
                        state.showKindChooser = true
                    }
                    SecondaryPillButton("电脑刷写说明", Icons.Rounded.OpenInNew, Modifier.weight(1f)) {
                        openUrl(state.context, "https://github.com/a2633063/SmartControl_Android_MQTT")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "官方服务停用的设备需先通过电脑刷入 zControl 固件，再回到 App 配网；刷写细节已收进「设置 → 开发者模式」。",
                    fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
                )
            }
        }
    }
}

@Composable
internal fun KindChooserScreen(state: AppState) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "选择要添加的设备型号，查看对应的配网 / 添加步骤。配网完成后回到 App 点击「扫描设备」即可发现。",
            fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
        )
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(10.dp)) {
            kindChoices.forEach { k ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(L3)
                        .clickable {
                            state.wizardKind = k.code
                            state.showKindChooser = false
                        }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(iconForDevice(k.code), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
                    }
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(kindLabel(k.code), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = OnSurface)
                        Text(k.hint, fontSize = 11.sp, color = OnSurfaceVariant)
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = OnSurfaceVariant, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
internal fun AddDeviceWizard(state: AppState, kind: String) {
    var guide by remember(kind) { mutableStateOf(emptyList<ProvisionGuide>()) }
    var loadError by remember(kind) { mutableStateOf<String?>(null) }
    LaunchedEffect(kind) {
        val result = withContext(Dispatchers.IO) { runCatching { RustBridge.provisionGuide(kind) } }
        result.onSuccess { guide = it }.onFailure { loadError = it.message ?: "未知错误" }
    }
    val hint = kindChoices.firstOrNull { it.code == kind }?.hint ?: ""
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(L2).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(iconForDevice(kind), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.size(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(kindLabel(kind), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = OnSurface)
                    Spacer(Modifier.height(2.dp))
                    Text(hint, fontSize = 11.sp, color = OnSurfaceVariant)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "请按下面的步骤操作。完成配网后回到 App 点击「已配网，去扫描设备」即可发现并添加。",
                fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 18.sp,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryPillButton("打开配置页 192.168.0.1", Icons.Rounded.OpenInNew, Modifier.weight(1f)) {
                    openUrl(state.context, "http://192.168.0.1")
                }
                SecondaryPillButton("详细文档", Icons.Rounded.OpenInNew, Modifier.weight(1f)) {
                    openUrl(state.context, kindDocUrl(kind))
                }
            }
        }
        when {
            loadError != null -> Text("载入配网步骤失败：${friendlyNativeError(loadError ?: "")}", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            guide.isEmpty() -> Text("正在载入配网步骤…", fontSize = 13.sp, color = OnSurfaceVariant)
            else -> guide.forEachIndexed { i, step ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(L2).padding(14.dp)) {
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("${i + 1}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(step.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = OnSurface)
                        Spacer(Modifier.height(4.dp))
                        Text(step.detail, fontSize = 12.sp, color = OnSurfaceVariant, lineHeight = 19.sp)
                    }
                }
            }
        }
        PillButton("已配网，去扫描设备", state.scanning, Icons.Rounded.Search, Modifier.fillMaxWidth()) {
            state.wizardKind = null
            state.detailMac = null
            state.tab = 1
            state.triggerRefresh()
        }
        Spacer(Modifier.height(8.dp))
    }
}
