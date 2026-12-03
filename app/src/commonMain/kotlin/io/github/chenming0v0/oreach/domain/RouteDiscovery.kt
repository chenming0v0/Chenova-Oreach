// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class RouteDiscovery(private val engine: EnginePort) {
    suspend fun discover(target: String, account: AccountState, tailscale: TailscaleState, port: Int?, network: String, invite: String, purpose: SessionPurpose = SessionPurpose.Diagnostic): List<ConnectionRoute> {
        if (target.isBlank() || target.length > 128 || (port != null && port !in 1..65535) || network !in listOf("tcp", "udp"))
            throw InputFailure("invalid_input")
        val profiles = account.profiles.filter { p -> account.controls[p.id]?.usableAt(account.now) == true &&
            account.identities.any { it.id == p.id && it.validAt(account.now) } }
        val response = parseObject(engine.request("routes", buildJsonObject {
            put("target_device_id", target); put("sources", JsonArray(profiles.map { it.controlSource() }))
            put("include_tailscale", tailscale.loggedIn)
            if (purpose == SessionPurpose.RemoteControl) put("requested_grant", purpose.wire)
            if (tailscale.loggedIn && purpose == SessionPurpose.RemoteControl) {
                put("tailscale_port", port ?: TAILNET_MEDIA_PORT); put("tailscale_network", "tcp")
            } else if (tailscale.loggedIn && port != null) { put("tailscale_port", port); put("tailscale_network", network) }
            if (invite.isNotBlank()) put("invite", invite.trim())
        }.toString()))
        return readRoutes(response, target, profiles, tailscale.loggedIn, purpose)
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
