// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.LocalEngine
import dev.chenova.oreach.ui.icon.AppIcons
import dev.chenova.oreach.ui.model.SessionState
import dev.chenova.oreach.ui.state.AppUiState
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 连接页：会话状态机展示 + 连接/断开操作。 */
@Composable
fun ConnectionPage(fingerprint: String, uiState: AppUiState, onBack: () -> Unit) {
    val session by uiState.session.collectAsState()
    val scope = rememberCoroutineScope()
    val engine = LocalEngine.current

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
            Spacer(Modifier.height(24.dp))
            when (val state = session) {
                is SessionState.Disconnected -> StatusBlock("未连接", "设备 $fingerprint")
                is SessionState.Discovering -> Spinner("正在发现对端…（${state.serverLabel}）")
                is SessionState.HolePunching -> PunchProgress(state)
                is SessionState.Handshaking -> Spinner("握手 ${state.step.name}…")
                is SessionState.Connected -> ConnectedCard(state)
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
                    onClick = { scope.launch { engine.connect(fingerprint, "community") } },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("连接")
                }
            }
        }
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
private fun ConnectedCard(state: SessionState.Connected) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(state.peerName, style = MiuixTheme.textStyles.title3)
            Text(
                "延迟 ${state.latencyMs} ms",
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                "对端指纹 ${state.peerFingerprint.take(8)}…",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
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
