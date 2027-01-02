// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import kotlin.time.Clock
import io.github.chenming0v0.oreach.domain.ConnectionState
import io.github.chenming0v0.oreach.domain.ConnectionStore
import io.github.chenming0v0.oreach.domain.LatencySample
import io.github.chenming0v0.oreach.domain.LatencyTarget
import io.github.chenming0v0.oreach.domain.RouteSource
import io.github.chenming0v0.oreach.domain.LinkPhase
import io.github.chenming0v0.oreach.ui.integration.tailscaleDisplayName
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import kotlin.time.Instant

@Composable
internal fun RouteCard(state: ConnectionState, store: ConnectionStore, now: Long, onServers: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val effective = state.routes.effective(state.routeTarget, now)
    val active = state.phase in listOf(LinkPhase.Connected, LinkPhase.TransportReady, LinkPhase.MediaAuthorized)
    FeatureCard(onClick = { expanded = true }) {
        val activeRouteLabel = state.activeRouteName?.let { if (state.activeSource == "tailscale" || state.tailnetSession != null) tailscaleDisplayName(it) else it }
        Text(if (active) "当前线路 · ${activeRouteLabel ?: "等待引擎状态"}" else "连接线路")
        if (active) {
            val source = when (state.activeSource) {
                "official" -> "官方"; "self_hosted" -> "自建"; "tailscale" -> "Tailscale"; else -> "邀请直连"
            }
            Hint("$source · ${state.activePath ?: state.info?.transport.orEmpty()} · ${state.phase.label}")
            LatencyValue(state.latency, now)
            Text("下次连接 · ${effective?.name ?: "请刷新并选择线路"}  ›")
            Hint("若需立即切换，请先断开，再重新连接。")
        } else {
            Text((if (state.routes.selectedId == null) "自动推荐 · " else "已选择 · ") + (effective?.name ?: "暂无可用线路") + "  ›")
            effective?.let { Hint("${it.source.label} · ${it.path}"); Hint(it.reason) }
            LatencyValue(effective?.latency, now)
        }
        if (state.routes.selectedId != null && effective == null) Hint("原选择已失效，请刷新并重新选择线路。")
    }
    OverlayDialog(show = expanded, title = "选择连接线路", backgroundColor = LocalTokens.current.card.copy(alpha = 0.98f),
        onDismissRequest = { expanded = false }) {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RouteOption("自动推荐", "优先选择当前可用路径", state.routes.selectedId == null, true) { store.selectRoute(null); expanded = false }
            state.routes.routes.forEach { route ->
                RouteOption(route.name, "${route.source.label} · ${route.path}\n${if (route.expiresAt?.let { it <= now } == true) "线路已过期，请刷新" else route.reason}", state.routes.selectedId == route.id, route.usableAt(now),
                    latency = route.latency, now = now, target = if (route.source in listOf(RouteSource.Official, RouteSource.SelfHosted)) LatencyTarget.Server else LatencyTarget.Device) { store.selectRoute(route.id); expanded = false }
            }
            Action("前往服务器与登录") { expanded = false; onServers() }
            Action("完成") { expanded = false }
        }
    }
}

@Composable
private fun RouteOption(title: String, summary: String, selected: Boolean, enabled: Boolean,
    latency: LatencySample? = null, now: Long = 0, target: LatencyTarget = LatencyTarget.Device, onClick: () -> Unit) {
    val colors = LocalTokens.current
    Card(modifier = Modifier.fillMaxWidth().heightIn(min = ComponentTokens.touchTarget).semantics {
        role = Role.RadioButton
        this.selected = selected
        if (!enabled) disabled()
    },
        insideMargin = PaddingValues(16.dp), cornerRadius = 16.dp,
        colors = CardDefaults.defaultColors(color = if (selected) colors.accent.copy(alpha = 0.18f) else colors.card),
        pressFeedbackType = PressFeedbackType.Sink, onClick = if (enabled) onClick else null) {
        Text((if (selected) "✓  " else "") + title, color = if (selected) colors.accent else colors.text)
        Hint(summary)
        if (!enabled) Hint("当前不可选择")
        LatencyValue(latency, now, target)
    }
}

@Composable
internal fun LatencyValue(sample: LatencySample?, now: Long, target: LatencyTarget = LatencyTarget.Device) {
    if (sample == null) Hint("${target.label} · 待测速") else {
        Hint("${sample.target.label}：${sample.label(maxOf(now, Clock.System.now().toEpochMilliseconds()))}")
        Hint("测量对象：${sample.targetId}")
        Hint("测量时间：${Instant.fromEpochMilliseconds(sample.measuredAt).toString().replace('T', ' ').removeSuffix("Z")} UTC")
    }
}
