// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.domain.TAILSCALE_NAME_HINT
import io.github.chenming0v0.oreach.domain.tailscaleHostname
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY
import io.github.chenming0v0.oreach.domain.TailscaleState
import io.github.chenming0v0.oreach.domain.TailscaleStore
import io.github.chenming0v0.oreach.ui.integration.tailscaleDisplayName

@Composable
internal fun TailscalePanel(state: TailscaleState, store: TailscaleStore, now: Long, onPeer: (SavedDevice) -> Unit) {
    var authKey by remember { mutableStateOf("") }
    val cleanSelfName = state.selfName?.let(::tailscaleDisplayName).orEmpty()
    var hostname by remember(cleanSelfName) { mutableStateOf(cleanSelfName) }
    Section("内置 Tailscale") {
        Hint(if (state.reconnecting) "正在重连" else if (state.loggedIn) "已登录 · ${state.displayName}" else "未登录 · ${state.backendState}")
        if (!state.initialized) Action("初始化内置 Tailscale", enabled = !state.busy, primary = true) { store.initialize() }
        else {
            if (!state.loggedIn) {
                Action("使用浏览器授权登录", enabled = !state.busy, primary = true) { store.loginInteractive() }
                state.loginUrl?.let { SelectableValue("复制此授权链接到浏览器完成登录，再刷新状态", it) }
                Input("一次性 Auth Key", authKey, { authKey = it }, enabled = !state.busy, password = true)
                Action("使用 Auth Key 登录", enabled = !state.busy && authKey.isNotBlank()) {
                    store.loginAuthKey(authKey); authKey = ""
                }
            } else {
                SelectableValue("真实身份名称", state.displayName)
                SelectableValue("本机 Tailnet 地址", state.addresses.joinToString("\n"))
                Input("本机 Tailscale 设备名", hostname, { hostname = it }, enabled = !state.busy)
                Hint(TAILSCALE_NAME_HINT)
                Action("保存 Tailscale 设备名", enabled = !state.busy && hostname.trim().isNotBlank() && hostname.trim() != cleanSelfName && tailscaleHostname(hostname) != state.selfName) {
                    store.renameSelf(hostname)
                }
                Action("退出 Tailscale", enabled = !state.busy) { store.logout() }
            }
            Action("刷新登录与 peer 状态", enabled = !state.busy) { store.refresh() }
        }
        if (state.busy) Hint("正在读取内置隧道状态。")
        state.peers.forEach { peer ->
            Hint("${tailscaleDisplayName(peer.name)} · ${if (state.reconnecting) "正在重连" else if (peer.online) "在线" else "离线"} · ${peer.path}")
            SelectableValue("Peer ID", peer.id)
            peer.targetIp?.let { Hint("探测目标 IP：$it") }
            LatencyValue(peer.latency, now)
            Action("测量到此设备的延迟", enabled = !state.busy && state.ready && peer.online) { store.ping(peer.id) }
            Action("选择此设备的 TS 线路", enabled = state.ready && peer.online) { onPeer(SavedDevice(peer.id, tailscaleDisplayName(peer.name), TAILSCALE_IDENTITY)) }
        }
    }
    NoticeCard(state.notice)
}
