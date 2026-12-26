package com.lxg.lihome.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxg.lihome.ui.theme.L2
import com.lxg.lihome.ui.theme.L3
import com.lxg.lihome.ui.theme.OnSurfaceVariant
import com.lxg.lihome.ui.theme.zControlTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZControlApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("zcontrol_ui", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val state = remember { AppState(context, prefs, scope) }
    val pickFirmware = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) state.onFirmwarePicked(uri)
    }

    DisposableEffect(Unit) {
        onDispose { state.activeServer.get()?.stop() }
    }

    // Keep the screen awake while the local firmware server is active (OTA pending or
    // below 100%) so locking/idle does not cut the device's download short.
    val view = LocalView.current
    val otaProgress = state.devices.firstOrNull { it.mac == state.detailMac }?.telemetry
        ?.let { asDouble(it.opt("ota_progress"))?.toInt() }
    val keepScreenOn = state.firmwareServer != null && (otaProgress == null || otaProgress in 0..99)
    DisposableEffect(keepScreenOn) {
        view.keepScreenOn = keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(Unit) { state.runPollLoop() }

    val inDetail = state.tab == 1 && state.detailMac != null
    val inWizard = state.tab == 1 && state.wizardKind != null
    val inChooser = state.tab == 1 && state.showKindChooser
    val inDev = state.tab == 3 && state.showDev
    val subPage = inDetail || inWizard || inChooser || inDev

    fun goBack() {
        when {
            inDetail -> state.detailMac = null
            inWizard -> state.wizardKind = null
            inChooser -> state.showKindChooser = false
            inDev -> state.showDev = false
        }
    }
    BackHandler(enabled = subPage) { goBack() }

    val title = when {
        inDetail -> "设备 / ${state.devices.firstOrNull { it.mac == state.detailMac }?.name ?: "详情"}"
        inWizard -> "添加设备 / ${kindLabel(state.wizardKind.orEmpty())}"
        inChooser -> "添加设备"
        inDev -> "开发者模式"
        else -> listOf("概览", "设备", "连接", "设置")[state.tab.coerceIn(0, 3)]
    }

    zControlTheme(accent = state.accent, themeMode = state.themeMode) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            title,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        if (subPage) {
                            IconButton(onClick = { goBack() }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                            }
                        }
                    },
                    actions = {
                        if (state.tab == 0 && !subPage) {
                            val scanAngle by animateFloatAsState(
                                targetValue = if (state.scanning) 360f else 0f,
                                animationSpec = tween(if (state.scanning) 900 else 0),
                                label = "scanRotation",
                            )
                            Box(
                                Modifier
                                    .padding(end = 12.dp)
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable { state.triggerRefresh() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (state.scanning) MaterialTheme.colorScheme.primaryContainer else L3,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Rounded.Refresh,
                                        contentDescription = "刷新数据",
                                        tint = if (state.scanning) MaterialTheme.colorScheme.primary else OnSurfaceVariant,
                                        modifier = Modifier.size(19.dp).graphicsLayer(rotationZ = scanAngle),
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            },
            bottomBar = {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    NavigationBar(
                        modifier = Modifier.clip(RoundedCornerShape(28.dp)).shadow(8.dp, RoundedCornerShape(28.dp)),
                        containerColor = L2,
                        tonalElevation = 0.dp,
                        windowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                    ) {
                        val items = listOf(
                            Triple(0, "概览", Icons.Rounded.Home),
                            Triple(1, "设备", Icons.Rounded.Devices),
                            Triple(2, "连接", Icons.Rounded.Cloud),
                            Triple(3, "设置", Icons.Rounded.Settings),
                        )
                        items.forEach { (id, label, icon) ->
                            NavigationBarItem(
                                selected = state.tab == id,
                                onClick = {
                                    state.tab = id
                                    state.detailMac = null
                                    state.wizardKind = null
                                    state.showKindChooser = false
                                    state.showDev = false
                                },
                                icon = { Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp)) },
                                label = {
                                    Text(
                                        label,
                                        fontSize = 11.sp,
                                        fontWeight = if (state.tab == id) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = OnSurfaceVariant,
                                    unselectedTextColor = OnSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            val page: @Composable () -> Unit = {
                when {
                    state.tab == 0 -> OverviewTab(state)
                    state.tab == 1 && state.showKindChooser -> KindChooserScreen(state)
                    state.tab == 1 && state.wizardKind != null -> AddDeviceWizard(state, state.wizardKind.orEmpty())
                    state.tab == 1 && state.detailMac != null -> DeviceDetailTab(state, state.detailMac.orEmpty()) { pickFirmware.launch(arrayOf("*/*")) }
                    state.tab == 1 -> DevicesTab(state)
                    state.tab == 2 -> ConnectionTab(state)
                    state.tab == 3 && state.showDev -> DeveloperTab(state)
                    else -> SettingsTab(state)
                }
            }
            Box(Modifier.fillMaxSize().padding(padding)) {
                val pullEnabled = state.tab == 0 || (state.tab == 1 && !subPage)
                if (pullEnabled) {
                    PullToRefreshBox(
                        isRefreshing = state.scanning,
                        onRefresh = state::triggerRefresh,
                        state = rememberPullToRefreshState(),
                        modifier = Modifier.fillMaxSize(),
                    ) { page() }
                } else {
                    page()
                }
            }
        }
    }
}
