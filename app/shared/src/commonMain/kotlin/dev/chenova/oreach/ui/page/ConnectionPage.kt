// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.LocalEngine
import dev.chenova.oreach.LocalStreaming
import dev.chenova.oreach.engine.StreamState
import dev.chenova.oreach.ui.component.GlassCard
import dev.chenova.oreach.ui.component.RoutePickerSheet
import dev.chenova.oreach.ui.icon.AppIcons
import dev.chenova.oreach.ui.model.RouteOption
import dev.chenova.oreach.ui.model.SessionState
import dev.chenova.oreach.ui.model.groupRoutes
import dev.chenova.oreach.ui.state.AppUiState
import kotlinx.coroutines.launch
import kotlin.random.Random
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 生成 4 位配对码（允许前导零）。 */
private fun generatePairingPin(): String =
    Random.nextInt(0, 10_000).toString().padStart(4, '0')

/** 连接页：会话状态机展示 + 连接/断开操作。 */
@Composable
fun ConnectionPage(fingerprint: String, uiState: AppUiState, onBack: () -> Unit) {
    val session by uiState.session.collectAsState()
    val routes by uiState.routes.collectAsState()
    val selectedRouteId by uiState.selectedRouteId.collectAsState()
    val selectedRoute = routes.firstOrNull { it.id == selectedRouteId }
    val scope = rememberCoroutineScope()
    val engine = LocalEngine.current
    val streaming = LocalStreaming.current
    val streamState by streaming.state.collectAsState()
    var routePickerVisible by remember { mutableStateOf(false) }
    var streamVisible by remember { mutableStateOf(false) }
    var hostAddress by remember { mutableStateOf("127.0.0.1") }
    var pairingPin by remember { mutableStateOf(generatePairingPin()) }
    var streamBusy by remember { mutableStateOf(false) }
    var streamError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(streamState) {
        if (streamState is StreamState.Streaming) streamVisible = true
        if (streamState is StreamState.Failed) {
            streamError = (streamState as StreamState.Failed).message
            streamBusy = false
        }
    }

    if (streamVisible) {
        StreamingScreen(host = hostAddress, onBack = { streamVisible = false })
        return
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = "连接",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = AppIcons.Back,
                        contentDescription = "返回",
                    )
                }
            },
        )
        Column(
            Modifier.fillMaxSize().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GlassCard {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "当前线路",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            (selectedRoute?.name ?: "自动") + (selectedRoute?.latencyMs?.let { " · $it ms" } ?: ""),
                            style = MiuixTheme.textStyles.main,
                        )
                    }
                    TextButton(
                        text = "切换",
                        onClick = { routePickerVisible = true },
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            if (streaming.isAvailable) GlassCard {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("高清串流", style = MiuixTheme.textStyles.title4)
                    Text(
                        "输入被控端地址，配对码会自动生成",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextField(
                        value = hostAddress,
                        onValueChange = { hostAddress = it },
                        label = "被控端地址",
                        singleLine = true,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "请在被控端输入配对码",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Text(
                                pairingPin,
                                style = MiuixTheme.textStyles.title1,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.testTag("pairing-pin"),
                            )
                        }
                        TextButton(
                            text = "换一个",
                            onClick = { pairingPin = generatePairingPin() },
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                    streamError?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, color = MiuixTheme.colorScheme.error, style = MiuixTheme.textStyles.footnote1)
                    }
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            streamBusy = true
                            streamError = null
                            scope.launch {
                                streaming.pair(hostAddress.trim(), pairingPin.trim())
                                    .onFailure {
                                        streamError = it.message ?: "配对失败"
                                        streamBusy = false
                                    }
                                    .onSuccess {
                                        pairingPin = ""
                                        streaming.start(hostAddress.trim())
                                            .onFailure {
                                                streamError = it.message ?: "启动串流失败"
                                                streamBusy = false
                                                pairingPin = generatePairingPin()
                                            }
                                    }
                            }
                        },
                        enabled = !streamBusy && hostAddress.isNotBlank() && pairingPin.length == 4,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (streamBusy) "准备串流…" else "配对并串流")
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            when (val state = session) {
                is SessionState.Disconnected -> StatusBlock("未连接", "设备 $fingerprint")
                is SessionState.Discovering -> Spinner("正在发现对端…（${state.serverLabel}）")
                is SessionState.HolePunching -> PunchProgress(state)
                is SessionState.Handshaking -> Spinner("握手 ${state.step.name}…")
                is SessionState.Connected -> ConnectedCard(state, selectedRoute)
                is SessionState.Failed -> FailedCard(state)
            }
            Spacer(Modifier.height(24.dp))
            if (session is SessionState.Connected) {
                Button(
                    onClick = { engine.disconnect() },
                    colors = ButtonDefaults.buttonColors(
                        color = MiuixTheme.colorScheme.error,
                        contentColor = MiuixTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("断开连接")
                }
            } else {
                Button(
                    onClick = {
                        scope.launch {
                            engine.connect(fingerprint, selectedRoute?.id ?: "community")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("连接")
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
private fun Spinner(text: String) {
    CircularProgressIndicator()
    Spacer(Modifier.height(16.dp))
    Text(text)
}

@Composable
private fun PunchProgress(state: SessionState.HolePunching) {
    val fraction = if (state.candidatesTotal == 0) 0f else state.candidatesTried.toFloat() / state.candidatesTotal
    LinearProgressIndicator(progress = fraction)
    Spacer(Modifier.height(8.dp))
    Text("打洞中（候选 ${state.candidatesTried}/${state.candidatesTotal}）")
}

@Composable
private fun ConnectedCard(state: SessionState.Connected, route: RouteOption?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(state.peerName, style = MiuixTheme.textStyles.title3)
            Text(
                if (state.latencyMs >= 0) "延迟 ${state.latencyMs} ms" else "延迟 —",
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                "对端指纹 ${state.peerFingerprint.take(8)}…",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            route?.let {
                Text(
                    "线路 ${it.name} · ${it.latencyMs ?: "—"} ms",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun FailedCard(state: SessionState.Failed) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("连接失败", color = MiuixTheme.colorScheme.error, style = MiuixTheme.textStyles.title3)
            Text(
                state.reason.name + (state.detail?.let { "：$it" } ?: ""),
                style = MiuixTheme.textStyles.body1,
            )
        }
    }
}

@Composable
private fun StatusBlock(title: String, subtitle: String) {
    Text(title, style = MiuixTheme.textStyles.title3)
    Text(
        subtitle,
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}
