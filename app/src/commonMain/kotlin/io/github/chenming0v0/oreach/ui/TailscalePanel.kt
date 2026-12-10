// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.domain.TAILSCALE_APP_TAG
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY
import io.github.chenming0v0.oreach.domain.TailscaleState
import io.github.chenming0v0.oreach.domain.TailscaleStore

@Composable
internal fun TailscalePanel(state: TailscaleState, store: TailscaleStore, now: Long, onPeer: (SavedDevice) -> Unit) {
    var authKey by remember { mutableStateOf("") }
    var hostname by remember(state.selfName) { mutableStateOf(state.selfName.orEmpty()) }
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
                Hint("保存后，Tailscale 会把新名称同步到 Tailnet；标签识别不受名称变化影响。")
                Action("保存 Tailscale 设备名", enabled = !state.busy && hostname.isNotBlank() && hostname.trim() != state.selfName) {
                    store.renameSelf(hostname)
                }
                if (!state.appTagAssigned) {
                    Hint("本机尚未获得 Tailscale 标签 $TAILSCALE_APP_TAG。请管理员授权当前账号申请此标签，并允许标签设备互访，再刷新状态。")
                }
                Action("退出 Tailscale", enabled = !state.busy) { store.logout() }
            }
            Action("刷新登录与 peer 状态", enabled = !state.busy) { store.refresh() }
        }
        if (state.busy) Hint("正在读取内置隧道状态。")
        state.peers.forEach { peer ->
            Hint("${peer.name} · ${if (state.reconnecting) "正在重连" else if (peer.online) "在线" else "离线"} · ${peer.path}")
            SelectableValue("Peer ID", peer.id)
            peer.targetIp?.let { Hint("探测目标 IP：$it") }
            LatencyValue(peer.latency, now)
            Action("测量到此设备的延迟", enabled = !state.busy && state.ready && peer.online) { store.ping(peer.id) }
            Action("选择此设备的 TS 线路", enabled = state.ready && peer.online) { onPeer(SavedDevice(peer.id, peer.name, TAILSCALE_IDENTITY)) }
        }
    }
    NoticeCard(state.notice)
}
