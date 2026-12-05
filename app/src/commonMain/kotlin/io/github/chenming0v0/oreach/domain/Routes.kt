// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock

enum class RouteSource(val label: String) { Direct("局域网 / 邀请直连"), Official("官方"), SelfHosted("自建"), Tailscale("Tailscale") }

data class ConnectionRoute(
    val id: String, val name: String, val source: RouteSource, val path: String, val available: Boolean, val reason: String,
    val profileId: String? = null, val targetDeviceId: String? = null, val latency: LatencySample? = null,
    val expiresAt: Long? = null, val grant: String? = null,
    val unavailableCode: String? = null,
    val sourceUnavailableReason: String? = null,
) {
    fun usableAt(now: Long) = available && sourceUnavailableReason == null && (expiresAt == null || expiresAt > now)
}

data class RouteSelection(val routes: List<ConnectionRoute> = emptyList(), val selectedId: String? = null) {
    fun effective(target: String? = null, now: Long = Clock.System.now().toEpochMilliseconds()): ConnectionRoute? {
        val available = routes.filter { it.usableAt(now) && (target == null || it.targetDeviceId == null || it.targetDeviceId == target) }
        // 显式选择失效时阻止拨号；刷新返回的新 ID 仍需用户重新选择。
        return if (selectedId != null) available.firstOrNull { it.id == selectedId }
        else available.sortedBy { it.source.ordinal }.firstOrNull()
    }
    fun choose(id: String?, now: Long = Clock.System.now().toEpochMilliseconds()): RouteSelection =
        if (id == null || routes.any { it.id == id && it.usableAt(now) }) copy(selectedId = id) else this
}

/** 这些是查询前的入口说明；账号线路只有 routes 响应才能变为可连接。 */
fun availableRoutes(account: AccountState, info: EngineInfo?, deviceLatency: LatencySample? = null): List<ConnectionRoute> = buildList {
    add(ConnectionRoute("direct", "Ornova 直连", RouteSource.Direct, "手动邀请", info?.capabilities?.get("direct_udp") == true,
        "完整邀请可直接验证；输入设备 ID 后可查询限时线路", latency = deviceLatency))
    if (account.profiles.none { it.source == IdentitySource.Official }) add(ConnectionRoute(
        "official-unconfigured", "官方服务", RouteSource.Official, "CF 公益服务", false, "官方服务地址尚未配置；公益服务不提供中继"))
    account.profiles.forEach { p ->
        add(ConnectionRoute("server:${p.id}", p.name,
            if (p.source == IdentitySource.Official) RouteSource.Official else RouteSource.SelfHosted, p.url, false,
            if (p.source == IdentitySource.Official && account.officialStatus != null) account.officialStatus.orEmpty()
            else if (account.identities.none { it.id == p.id && it.validAt(account.now) }) "未登录，前往服务器页登录"
            else if (account.controls[p.id]?.usableAt(account.now) != true) "本机尚未注册，请查看服务器提示"
            else "已注册；输入目标后向引擎查询线路", p.id))
    }
    add(ConnectionRoute("tailscale", "Tailscale", RouteSource.Tailscale, "内置 tsnet", false,
        "在服务器页登录，选择真实 peer 并填写目标端口后查询线路"))
}

internal fun invitationPayload(invite: String, selection: RouteSelection): JsonObject {
    if (selection.selectedId != null && selection.selectedId != "direct") throw InputFailure("route_unavailable")
    return buildJsonObject { put("invite", invite) }
}

internal fun routePayload(route: ConnectionRoute, target: String, now: Long): JsonObject {
    if (route.expiresAt == null || !route.available || route.targetDeviceId != target) throw InputFailure("route_unavailable")
    if (!route.usableAt(now)) throw InputFailure("route_expired")
    return buildJsonObject { put("route_id", route.id); put("target_device_id", target); put("bind_addr", "0.0.0.0:0") }
}
