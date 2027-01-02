// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*

/** 设备页和控制入口共用同一身份判断，名称、系统和离线状态不能证明是本机。 */
fun UiSnapshot.isLocalDevice(device: SavedDevice): Boolean {
    if (account.isLocalTarget(device, connection.info, tailscale)) return true
    // 刚签发的本机协助编号可能尚未出现在设备列表中。不同服务实例的同号伙伴互不影响。
    if (device.profileId == TAILSCALE_IDENTITY || device.id.length != 9) return false
    val target = device.ownerInstance ?: account.controls[device.profileId]?.instanceId
    return localAssistIds.any { (owner, id) -> id == device.id && (target == null || target == owner.instance) }
}

fun UiSnapshot.localSourceKeys(): List<String> = buildList {
    assistanceProfiles().forEach { add(sourceKey(it.id)) }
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

const val TAILNET_PEER_READINESS = "TS 组网在线，远控状态待确认。请在对端打开辰夕易达后尝试连接。"
