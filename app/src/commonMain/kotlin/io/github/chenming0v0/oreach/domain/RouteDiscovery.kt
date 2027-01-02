// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun SavedDevice.requireRouteOwner(account: AccountState) {
    if (assistId != null) throw InputFailure("source_mismatch")
    if (ownerAccount == null && ownerInstance == null) return
    val owner = account.controls[profileId] ?: throw InputFailure("source_mismatch")
    if (owner.profileId != profileId || owner.accountId != ownerAccount || owner.instanceId != ownerInstance)
        throw InputFailure("source_mismatch")
}

/** 限时线路仅属于查询时的登记或 TS 登录。状态刷新不应使旧线路转归另一个账号。 */
internal class ControlRouteOrigin(account: AccountState, node: TailscaleState, target: String, port: Int?) {
    private val registrations = account.controls
    private val selfId = node.selfId
    private val loginAt = node.loginAt
    private val peerDeviceId = node.peers.singleOrNull { it.id == target }?.let(node::verifiedDeviceId)
    private val sameAccountOnly = (port ?: TAILNET_MEDIA_PORT) == TAILNET_MEDIA_PORT

    fun requireCurrent(device: SavedDevice, account: AccountState, tailscale: TailscaleState, now: Long) {
        val source = device.profileId ?: throw InputFailure("source_mismatch")
        device.requireRouteOwner(account)
        if (source == TAILSCALE_IDENTITY) {
            if (!tailscale.ready || selfId != tailscale.selfId || loginAt != tailscale.loginAt) throw InputFailure("source_mismatch")
            val peer = tailscale.peers.singleOrNull { it.id == device.id } ?: throw InputFailure("route_unavailable")
            if (!peer.online) throw InputFailure("device_offline")
            if (!tailscale.hasNodeIdentity(peer)) throw InputFailure("route_unavailable")
            if (sameAccountOnly && peer.sameAccount != true) throw InputFailure("permission_denied")
            if (peerDeviceId != null && tailscale.verifiedDeviceId(peer) != peerDeviceId) throw InputFailure("identity_changed")
            return
        }
        val current = account.controls[source] ?: throw InputFailure("source_mismatch")
        if (registrations[source]?.sameRegistration(current) != true || !current.usableAt(now) || !account.routeAllowed(source, now))
            throw InputFailure("source_mismatch")
        if (device.ownerAccount != null) account.servers[source]?.let { server ->
            val remote = server.devices.singleOrNull { it.profileId == source && it.id == device.id }
            if (remote == null || !remote.onlineAt(now) || !remote.acceptingSessions) throw InputFailure("device_offline")
        }
    }
}

internal class RouteDiscovery(private val engine: EnginePort, private val isLocalTarget: (SavedDevice) -> Boolean = { false }) {
    suspend fun discover(target: String, account: AccountState, tailscale: TailscaleState, port: Int?, network: String, invite: String,
        purpose: SessionPurpose = SessionPurpose.Diagnostic, selected: SavedDevice? = null, info: EngineInfo? = null): List<ConnectionRoute> {
        if (target.isBlank() || target.length > 128 || (port != null && port !in 1..65535) || network !in listOf("tcp", "udp"))
            throw InputFailure("invalid_input")
        // 设备页已固定账号来源，避免把目标发给无关服务器并串行等待其 HTTPS 请求。
        val remote = purpose == SessionPurpose.RemoteControl
        val source = selected?.takeIf { remote }?.profileId
        if (remote) {
            val device = selected ?: SavedDevice(target, target)
            if (device.id != target) throw InputFailure("source_mismatch")
            if (account.isLocalTarget(device, info, tailscale) || isLocalTarget(device)) throw InputFailure("self_target")
            device.requireRouteOwner(account)
        }
        val includeTailnet = tailscale.ready && (source == null || source == TAILSCALE_IDENTITY)
        val profiles = account.profiles.filter { p ->
            (source == null || source == p.id) && account.controls[p.id]?.usableAt(account.now) == true &&
                account.routeAllowed(p.id, account.now)
        }
        if (source != null && source != TAILSCALE_IDENTITY && profiles.size != 1) throw InputFailure("source_mismatch")
        val response = parseObject(engine.request("routes", buildJsonObject {
            put("target_device_id", target); put("sources", JsonArray(profiles.map { it.controlSource() }))
            put("include_tailscale", includeTailnet)
            if (remote) put("requested_grant", purpose.wire)
            if (includeTailnet && remote) {
                put("tailscale_port", port ?: TAILNET_MEDIA_PORT); put("tailscale_network", "tcp")
            } else if (includeTailnet && port != null) { put("tailscale_port", port); put("tailscale_network", network) }
            if (invite.isNotBlank()) put("invite", invite.trim())
        }.toString()))
        return readRoutes(response, target, profiles, includeTailnet, purpose)
    }
}

internal fun readRoutes(value: JsonObject, target: String, profiles: List<ServerProfile>, tailscaleLoggedIn: Boolean, purpose: SessionPurpose = SessionPurpose.Diagnostic): List<ConnectionRoute> {
    if (value.requiredText("target_device_id") != target) throw InputFailure("source_mismatch")
    val generated = value.integer("generated_at") ?: throw InputFailure("invalid_response")
    return (value["routes"] as? JsonArray ?: throw InputFailure("invalid_response")).mapIndexed { index, item ->
        val route = item as? JsonObject ?: throw InputFailure("invalid_response")
        val source = when (route.requiredText("source")) {
            "official" -> RouteSource.Official; "self_hosted" -> RouteSource.SelfHosted
            "tailscale" -> RouteSource.Tailscale; "direct" -> RouteSource.Direct
            else -> throw InputFailure("source_mismatch")
        }
        val profileId = route.text("profile_id")
        val profile = profiles.firstOrNull { it.id == profileId }
        val available = route.flag("available")
        val unavailable = if (available) null else route.text("reason_code") ?: "route_unavailable"
        if (source in listOf(RouteSource.Official, RouteSource.SelfHosted) && profile == null) throw InputFailure("source_mismatch")
        if (available && ((source == RouteSource.Tailscale && !tailscaleLoggedIn) ||
            (source == RouteSource.Official && profile?.source != IdentitySource.Official) ||
            (source == RouteSource.SelfHosted && profile?.source != IdentitySource.SelfHosted))) throw InputFailure("source_mismatch")
        if (available && route.requiredText("target_device_id") != target) throw InputFailure("source_mismatch")
        val expiry = if (available) route.integer("expires_at") ?: throw InputFailure("invalid_response") else null
        if (expiry != null && (expiry <= generated || expiry > generated + 30_000)) throw InputFailure("route_expired")
        val grant = route.text("grant")
        if (source == RouteSource.Tailscale && (profileId != null || route.text("peer_public_key") != null)) throw InputFailure("source_mismatch")
        if (available && grant != (if (source == RouteSource.Tailscale && purpose == SessionPurpose.Diagnostic) "transport_socket" else purpose.wire))
            throw InputFailure("invalid_response")
        val latency = (route["latency"] as? JsonObject)?.let { measurement ->
            val measurementTarget = when (measurement.requiredText("target")) {
                "server" -> LatencyTarget.Server; "device" -> LatencyTarget.Device; else -> throw InputFailure("invalid_response")
            }
            val expectedId = if (measurementTarget == LatencyTarget.Server) profile?.url else target
            // 自建中继的未测样本可以省略目标，显式提供的目标仍须匹配。
            val id = if (measurement.text("measurement_state") == "unmeasured" && "target_id" !in measurement) {
                expectedId?.takeIf { it.isNotBlank() } ?: throw InputFailure("invalid_response")
            } else measurement.requiredText("target_id")
            if (id != expectedId) throw InputFailure("source_mismatch")
            readMeasurement(measurement, measurementTarget, id)
        }
        ConnectionRoute(if (available) route.requiredText("route_id") else "unavailable:$index:${profileId.orEmpty()}",
            profile?.name ?: route.text("name") ?: source.label, source, route.text("path") ?: "尚无可用路径", available,
            if (unavailable == null) "可连接 · 30 秒内有效" else noticeForCode(unavailable).message,
            profileId, target, latency, expiry, grant, unavailableCode = unavailable)
    }.also { routes ->
        val ids = routes.filter { it.available }.map { it.id }
        if (ids.distinct().size != ids.size) throw InputFailure("invalid_response")
    }
}
