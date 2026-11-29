// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class RouteSource(val label: String) { Direct("局域网 / 邀请直连"), Official("官方"), SelfHosted("自建"), Tailscale("Tailscale") }

data class ConnectionRoute(
    val id: String,
    val name: String,
    val source: RouteSource,
    val path: String,
    val available: Boolean,
    val reason: String,
    val profileId: String? = null,
    val targetDeviceId: String? = null,
    val latency: LatencySample? = null,
)

data class RouteSelection(val routes: List<ConnectionRoute> = emptyList(), val selectedId: String? = null) {
    fun effective(target: String? = null): ConnectionRoute? {
        val available = routes.filter { it.available && (it.targetDeviceId == null || it.targetDeviceId == target) }
        // 显式选择失效时阻止拨号，交由用户重新选择；自动模式按可用路径推荐。
        return if (selectedId != null) available.firstOrNull { it.id == selectedId }
        else available.sortedBy { it.source.ordinal }.firstOrNull()
    }
    fun choose(id: String?): RouteSelection = if (id == null || routes.any { it.id == id && it.available }) copy(selectedId = id) else this
}

/** 现有引擎仅实现邀请直连，其余项保留登录入口与真实不可用原因。 */
fun availableRoutes(account: AccountState, info: EngineInfo?, deviceLatency: LatencySample? = null): List<ConnectionRoute> = buildList {
    add(ConnectionRoute("direct", "Ornova 直连", RouteSource.Direct, "邀请中的对端地址", info?.capabilities?.get("direct_udp") == true,
        if (info?.capabilities?.get("direct_udp") == true) "${info?.transport.orEmpty()} · 等待邀请；握手后确认设备可达" else "当前引擎未提供直连能力", latency = deviceLatency))
    if (account.profiles.none { it.source == IdentitySource.Official }) add(ConnectionRoute(
        "official-unconfigured", "官方服务", RouteSource.Official, "CF 公益服务", false, "官方服务地址尚未发布；公益服务不提供中继"))
    account.profiles.forEach { profile ->
        val identity = account.identities.firstOrNull { it.id == profile.id && it.validAt(account.now) }
        val server = account.servers[profile.id]
        add(ConnectionRoute("server:${profile.id}", profile.name,
            if (profile.source == IdentitySource.Official) RouteSource.Official else RouteSource.SelfHosted,
            profile.url, false, when {
                identity == null -> "未登录，前往服务器页登录"
                server == null -> "已登录，等待读取服务能力"
                profile.source == IdentitySource.Official -> "已登录；公益服务无中继，设备协调拨号尚未接入"
                server.relaySupported -> "服务器支持中继，当前引擎尚未提供线路拨号接口"
                else -> "已登录；服务器未提供可用中继，设备协调拨号尚未接入"
            }, profile.id, latency = server?.latency))
    }
    add(ConnectionRoute("tailscale", "Tailscale", RouteSource.Tailscale, "进程内 tsnet", false,
        if (info?.capabilities?.get("tailscale") == true) "隧道能力存在；身份与 peer 路径接口尚未接入" else "当前引擎尚未提供进程内 Tailscale"))
}

internal fun invitationPayload(invite: String, selection: RouteSelection): JsonObject {
    val route = selection.effective() ?: throw InputFailure("unavailable")
    // 当前 ConnectInput 拒绝未知字段。唯一已实现路径通过既有 connect 操作实际拨号。
    if (route.id != "direct" || route.source != RouteSource.Direct) throw InputFailure("unsupported")
    return buildJsonObject { put("invite", invite) }
}
