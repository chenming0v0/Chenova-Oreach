// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

const val TAILSCALE_IDENTITY = "builtin:tailscale"
const val TAILSCALE_APP_TAG = "tag:mofo-remote"

data class TailscalePeer(val id: String, val name: String, val addresses: List<String>, val online: Boolean,
    val path: String, val latency: LatencySample?, val targetIp: String?)

data class TailscaleState(
    val initialized: Boolean = false, val loggedIn: Boolean = false, val displayName: String = "",
    val loginUrl: String? = null, val backendState: String = "未初始化", val addresses: List<String> = emptyList(),
    val peers: List<TailscalePeer> = emptyList(), val loginAt: Long = 0, val busy: Boolean = false, val notice: Notice? = null,
    val selfId: String? = null, val selfName: String? = null,
    val appTagAssigned: Boolean = false, val reconnecting: Boolean = false,
) {
    val ready: Boolean get() = loggedIn && !reconnecting
    val identityKnown: Boolean get() = loggedIn || (initialized && !reconnecting)
    val identity: LoginIdentity? get() = if (loggedIn && displayName.isNotBlank())
        LoginIdentity(TAILSCALE_IDENTITY, IdentitySource.Tailscale, "内置 Tailscale", displayName, "", loginAt) else null
}

internal fun JsonObject.stringList(key: String): List<String> = (get(key) as? JsonArray ?: throw InputFailure("invalid_response"))
    .map { (it as? kotlinx.serialization.json.JsonPrimitive)?.content ?: throw InputFailure("invalid_response") }

internal fun JsonObject.stringListOrEmpty(key: String): List<String> =
    if (get(key) == null) emptyList() else stringList(key)

internal fun readMeasurement(value: JsonObject, target: LatencyTarget, targetId: String): LatencySample? {
    val state = value.requiredText("measurement_state")
    if (state == "unmeasured") return null
    if (state !in listOf("success", "ok", "unreachable", "stale")) throw InputFailure("invalid_response")
    val measured = value.integer("measured_at") ?: if (state == "unreachable") 0 else throw InputFailure("invalid_response")
    val rtt = value.number("rtt_ms")
    if (state in listOf("ok", "success") && (rtt == null || !rtt.isFinite() || rtt < 0)) throw InputFailure("invalid_response")
    return LatencySample(target, targetId, measured, if (state == "unreachable") null else rtt,
        reachable = state != "unreachable", measurementState = state)
}

internal fun readTailscale(value: JsonObject, previous: TailscaleState, now: Long): TailscaleState {
    val loggedIn = value.flag("logged_in")
    val name = value.text("display_name").orEmpty()
    val backend = value.requiredText("backend_state")
    if (loggedIn && backend != "Running") throw InputFailure("invalid_response")
    val selfTags = (value["self"] as? JsonObject)?.stringListOrEmpty("tags").orEmpty()
    val peers = (value["peers"] as? JsonArray ?: throw InputFailure("invalid_response")).mapNotNull {
        val peer = it as? JsonObject ?: throw InputFailure("invalid_response")
        val tags = peer.stringListOrEmpty("tags")
        if (TAILSCALE_APP_TAG !in tags) return@mapNotNull null
        val id = peer.requiredText("id")
        TailscalePeer(id, peer.requiredText("name"), peer.stringList("addresses"), peer.flag("online"),
            peer.requiredText("path"), readMeasurement(peer, LatencyTarget.Device, id), peer.text("target_ip"))
    }
    val url = value.text("login_url")?.takeIf { it.isNotBlank() }
    if (url != null && !url.startsWith("https://")) throw InputFailure("invalid_response")
    if (!loggedIn && backend !in setOf("NeedsLogin", "NeedsMachineAuth") && !value.flag("login_required")) {
        return previous.copy(initialized = true, reconnecting = true, backendState = backend, loginUrl = null, notice = null)
    }
    return TailscaleState(initialized = true, loggedIn = loggedIn, displayName = name,
        loginUrl = if (loggedIn) null else url, backendState = backend, addresses = value.stringList("local_addresses"),
        selfId = if (loggedIn) (value["self"] as? JsonObject)?.text("id") else null,
        selfName = if (loggedIn) (value["self"] as? JsonObject)?.text("name") else null,
        peers = if (loggedIn) peers else emptyList(),
        appTagAssigned = loggedIn && TAILSCALE_APP_TAG in selfTags,
        loginAt = if (loggedIn && previous.loggedIn && previous.displayName == name) previous.loginAt else now)
}
