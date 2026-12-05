// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal enum class RemoteTailnetPath(val label: String, val relayed: Boolean) {
    DIRECT("P2P 直连", false), DERP("DERP 中继", true), PEER_RELAY("节点中继", true),
}

/** 只采纳当前媒体对端和地址的有效探测，候选线路中的旧路径不能作为当前模式。 */
internal fun UiSnapshot.remoteTailnetPath(): RemoteTailnetPath? {
    val auth = media.authorization?.takeIf { it.source == MediaAuthorizationSource.Tailscale } ?: return null
    val identity = auth.tailnet ?: return null
    if (!tailscale.loggedIn || identity.localIp !in tailscale.addresses) return null
    val peer = tailscale.peers.firstOrNull { it.id == auth.peerDeviceId && it.online && it.targetIp == identity.peerIp } ?: return null
    val sample = peer.latency ?: return null
    if (sample.target != LatencyTarget.Device || sample.targetId != peer.id || !sample.reachable || sample.stale(nowMillis) ||
        sample.measurementState !in listOf("ok", "success")) return null
    return when (peer.path) {
        "direct" -> RemoteTailnetPath.DIRECT
        "derp" -> RemoteTailnetPath.DERP
        "peer_relay" -> RemoteTailnetPath.PEER_RELAY
        else -> null
    }
}

/** 远控有画面后持续探测同一 Tailnet 地址；观看模式保留采样，停止会话后取消轮询。 */
internal suspend fun UiRuntime.observeRemoteTailnetPath() {
    media.state.map { state ->
        state.authorization?.takeIf { state.canPresent && !state.stopBusy && it.source == MediaAuthorizationSource.Tailscale }
    }.distinctUntilChanged().collectLatest { auth ->
        val identity = auth?.tailnet ?: return@collectLatest
        while (true) {
            tunnelOperation {
                val current = media.state.value
                val tunnel = tunnels.state.value
                if (current.authorization == auth && current.canPresent && !current.stopBusy && tunnel.loggedIn &&
                    identity.localIp in tunnel.addresses && tunnel.peers.any { it.id == auth.peerDeviceId && it.online }) {
                    tunnels.ping(auth.peerDeviceId, identity.peerIp, timeoutMs = 2_000)
                }
            }
            delay(5_000)
        }
    }
}
