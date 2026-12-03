// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

/** 监听和批准共用本机就绪条件；Tailnet 身份不依赖官方或自建账号。 */
internal fun ConnectionState.tailnetHostNotice(
    loggedIn: Boolean,
    platform: MediaPlatformState,
    retainsMediaResources: Boolean,
): Notice? = when {
    !loggedIn -> Notice("unauthorized", "请先登录 Tailscale。")
    phase == LinkPhase.Failed -> Notice("invalid_state", "连接状态异常，请先停止连接后重试。")
    info == null || phase == LinkPhase.Unknown -> Notice("invalid_state", "正在读取引擎状态，请稍后再开启 Tailscale 远程协助。")
    info.capabilities["direct_udp"] != true && info.capabilities["tailscale"] != true ->
        Notice("unsupported", "当前引擎未提供可用的连接能力，请更新匹配的引擎。")
    retainsMediaResources -> Notice("busy", "上一次远程协助仍占用媒体资源，请先停止并等待回收完成。")
    busy || phase != LinkPhase.Idle -> Notice("busy", "当前连接尚未结束，请先停止连接再开启 Tailscale 远程协助。")
    routesBusy -> Notice("busy", "正在查询设备线路，请等待查询完成后重试。")
    deviceChoices.isNotEmpty() -> Notice("busy", "还有待确认的连接目标，请先完成或取消设备选择。")
    !platform.hostAvailable -> Notice("unsupported", platform.hostReason)
    else -> null
}
