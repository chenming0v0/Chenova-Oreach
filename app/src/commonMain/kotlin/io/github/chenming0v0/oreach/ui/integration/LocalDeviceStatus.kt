// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*

/** 仅使用本机引擎和已注册身份判断，不以设备名称合并远端节点。 */
fun UiSnapshot.isLocalDevice(device: SavedDevice): Boolean = when (device.profileId) {
    TAILSCALE_IDENTITY -> device.id == tailscale.selfId ||
        (tailscale.loggedIn && tailscale.selfId == null && device.id == connection.info?.deviceId)
    else -> device.id == connection.info?.deviceId ||
        account.controls[device.profileId]?.deviceId == device.id
}

fun UiSnapshot.localSourceKeys(): List<String> = buildList {
    account.controls.values.filter { control -> control.usableAt(nowMillis / 1000) &&
        account.identities.any { it.id == control.profileId && it.validAt(nowMillis / 1000) }
    }.sortedBy { it.source.ordinal }.forEach { add(sourceKey(it.profileId)) }
    if (tailscale.loggedIn) add("ts")
}.distinct()

fun UiSnapshot.localTailnetStatus(): String = when {
    tailscale.reconnecting -> "TS 正在重连"
    tailscale.notice != null -> tailscale.notice.message
    !tailscale.loggedIn -> "TS 未联网 · ${tailscale.backendState}"
    tailnetHost.notice != null -> tailnetHost.notice.message
    tailnetHost.listening && media.platform.hostAvailable -> "TS 已联网 · 同账号可远控"
    else -> "TS 已联网 · 正在准备远控"
}

const val TAILNET_PEER_READINESS = "TS 组网在线。同账号设备打开应用后可直接连接。"
