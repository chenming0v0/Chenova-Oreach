// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.LocalEngine
import dev.chenova.oreach.ui.icon.AppIcons
import dev.chenova.oreach.ui.model.PairedDevice
import dev.chenova.oreach.ui.state.AppUiState
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/** 首页：被控端开关 + 已配对设备列表。 */
@Composable
fun HomePage(uiState: AppUiState, onConnect: (String) -> Unit) {
    val devices by uiState.devices.collectAsState()
    val host by uiState.host.collectAsState()
    val scope = rememberCoroutineScope()
    val engine = LocalEngine.current

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = "设备")
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        ) {
            item(key = "host-title") { SmallTitle("被控端") }
            item(key = "host-switch") {
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    SwitchPreference(
                        title = "允许被控制",
                        summary = if (host.enabled) {
                            "监听端口 ${host.listeningPort ?: "…"} · 局域网广播${if (host.lanBeaconActive) "开启" else "关闭"}"
                        } else {
                            "已关闭"
                        },
                        checked = host.enabled,
                        onCheckedChange = { enabled ->
                            uiState.setHostEnabledLocal(enabled)
                            scope.launch { engine.setHostEnabled(enabled) }
                        },
                    )
                }
            }
            item(key = "devices-title") { SmallTitle("已配对设备") }
            if (devices.isEmpty()) {
                item(key = "empty") { EmptyDevices() }
            } else {
                items(devices.size, key = { devices[it].id }) { index ->
                    val device = devices[index]
                    DeviceCard(device, onConnect = { onConnect(device.fingerprint) })
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun EmptyDevices() {
    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = AppIcons.Device,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            Text("暂无已配对设备", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Text(
                "在另一台设备上打开 MoFo 并配对",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun DeviceCard(device: PairedDevice, onConnect: () -> Unit) {
    Card(onClick = onConnect, pressFeedbackType = PressFeedbackType.Sink) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = AppIcons.Device,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MiuixTheme.textStyles.main)
                Text(
                    "指纹 ${device.fingerprint.take(8)}…" + if (device.viaTailnet) " · Tailnet" else " · 局域网",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            TextButton(
                text = "连接",
                onClick = onConnect,
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}
