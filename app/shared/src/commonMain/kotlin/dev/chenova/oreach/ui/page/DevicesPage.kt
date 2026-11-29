// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.LocalEngine
import dev.chenova.oreach.LocalHost
import dev.chenova.oreach.ui.component.GlassCard
import dev.chenova.oreach.ui.component.RoutePickerSheet
import dev.chenova.oreach.ui.icon.AppIcons
import dev.chenova.oreach.ui.model.DeviceOs
import dev.chenova.oreach.ui.model.PairedDevice
import dev.chenova.oreach.ui.model.RouteOption
import dev.chenova.oreach.ui.model.groupRoutes
import dev.chenova.oreach.ui.state.AppUiState
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 我的设备：对齐 UU 远程的在线/离线分组卡片。
 * 被控端开关保留在列表顶部，避免功能被布局重构吞掉。
 */
@Composable
fun DevicesPage(uiState: AppUiState, onConnect: (String) -> Unit) {
    val devices by uiState.devices.collectAsState()
    val routes by uiState.routes.collectAsState()
    val selectedRouteId by uiState.selectedRouteId.collectAsState()
    val scope = rememberCoroutineScope()
    val engine = LocalEngine.current
    val hostBridge = LocalHost.current
    val hostRuntime by hostBridge.state.collectAsState()
    var routePickerVisible by remember { mutableStateOf(false) }
    var hostError by remember { mutableStateOf<String?>(null) }
    val pendingPins = remember { mutableStateMapOf<String, String>() }
    val selectedRoute = routes.firstOrNull { it.id == selectedRouteId }

    LaunchedEffect(Unit) {
        while (true) {
            uiState.refreshDevices()
            delay(5_000)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = "我的设备",
            actions = {
                TextButton(
                    text = "刷新发现",
                    onClick = { scope.launch { uiState.refreshDevices() } },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            },
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        ) {
            item(key = "host") {
                Card(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = "允许被控制",
                        summary = if (hostRuntime.pendingPairings.isNotEmpty()) {
                            "有 ${hostRuntime.pendingPairings.size} 个配对请求待批准"
                        } else if (hostRuntime.enabled) {
                            hostRuntime.status
                        } else {
                            "已关闭"
                        },
                        checked = hostRuntime.enabled,
                        onCheckedChange = { enabled ->
                            scope.launch { hostBridge.setEnabled(enabled) }
                        },
                    )
                    hostRuntime.pendingPairings.forEach { pending ->
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Text(
                                "${pending.name} · ${pending.address}",
                                style = MiuixTheme.textStyles.body1,
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextField(
                                    value = pendingPins[pending.id].orEmpty(),
                                    onValueChange = { value ->
                                        pendingPins[pending.id] =
                                            value.filter { it.isDigit() }.take(4)
                                    },
                                    label = "客户端显示的 4 位配对码",
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    text = "批准",
                                    onClick = {
                                        val pin = pendingPins[pending.id].orEmpty()
                                        scope.launch {
                                            hostBridge.approve(pending.id, pin)
                                                .onSuccess {
                                                    hostError = null
                                                    pendingPins.remove(pending.id)
                                                }
                                                .onFailure {
                                                    hostError = it.message ?: "批准失败"
                                                }
                                        }
                                    },
                                    enabled = pendingPins[pending.id]?.length == 4,
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                )
                            }
                        }
                    }
                    hostError?.let { message ->
                        Text(
                            message,
                            color = MiuixTheme.colorScheme.error,
                            style = MiuixTheme.textStyles.footnote1,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            val online = devices.filter { it.online }
            val offline = devices.filterNot { it.online }

            item(key = "online-title") { DeviceGroupTitle("在线设备", online.size) }
            if (online.isEmpty()) {
                item(key = "online-empty") { EmptyDevices("暂无在线设备") }
            } else {
                items(online.size, key = { online[it].id }) { index ->
                    DeviceCard(
                        device = online[index],
                        route = selectedRoute,
                        onConnect = { onConnect(online[index].fingerprint) },
                        onChooseRoute = { routePickerVisible = true },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }

            item(key = "offline-title") { DeviceGroupTitle("最近连接", offline.size) }
            if (offline.isEmpty()) {
                item(key = "offline-empty") {
                    EmptyDevices("暂无最近连接。开启被控端或局域网发现后，设备会出现在这里。")
                }
            } else {
                items(offline.size, key = { offline[it].id }) { index ->
                    DeviceCard(
                        device = offline[index],
                        route = null,
                        onConnect = { },
                        onChooseRoute = { routePickerVisible = true },
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    if (routePickerVisible) {
        RoutePickerSheet(
            groups = groupRoutes(routes),
            selectedId = selectedRouteId,
            onSelect = { route ->
                uiState.selectRoute(route)
                routePickerVisible = false
            },
            onDismiss = { routePickerVisible = false },
        )
    }
}

@Composable
private fun DeviceGroupTitle(title: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$title $count",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = AppIcons.Chevron,
            contentDescription = null,
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.size(14.dp),
        )
    }
}

@Composable
private fun EmptyDevices(text: String) {
    GlassCard {
        Text(
            text,
            Modifier.fillMaxWidth().padding(20.dp),
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun DeviceCard(
    device: PairedDevice,
    route: RouteOption?,
    onConnect: () -> Unit,
    onChooseRoute: () -> Unit,
) {
    GlassCard(onClick = { if (device.online) onConnect() }) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(76.dp)
                    .height(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(coverBrush(device.os)),
            ) {
                Icon(
                    imageVector = if (device.os == DeviceOs.ANDROID) AppIcons.Device else AppIcons.Home,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.92f),
                    modifier = Modifier.align(Alignment.Center).size(24.dp),
                )
                if (device.online) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .size(8.dp)
                            .background(Color(0xFF34C759), CircleShape),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MiuixTheme.textStyles.main)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (device.os == DeviceOs.ANDROID) AppIcons.Device else AppIcons.Home,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        (if (device.os == DeviceOs.ANDROID) "Android" else "Windows") +
                            " · " + device.fingerprint.take(8) + "…",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (device.online) {
                    Text(
                        "线路：${route?.name ?: "自动"}${route?.latencyMs?.let { " · $it ms" } ?: ""}",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.primary,
                    )
                } else {
                    Text(
                        "离线",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            if (device.online) {
                TextButton(
                    text = "连接",
                    onClick = onConnect,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            Icon(
                imageVector = AppIcons.Chevron,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(16.dp),
            )
        }
        if (device.online) {
            Row(
                Modifier.fillMaxWidth().padding(start = 98.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "选择线路",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "切换",
                    onClick = onChooseRoute,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

private fun coverBrush(os: DeviceOs): Brush = if (os == DeviceOs.ANDROID) {
    Brush.linearGradient(listOf(Color(0xFF2FB6A8), Color(0xFF3F7BFF)))
} else {
    Brush.linearGradient(listOf(Color(0xFF3F6BFF), Color(0xFF8A6BFF)))
}
