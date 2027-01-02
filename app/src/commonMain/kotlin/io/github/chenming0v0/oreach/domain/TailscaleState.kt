// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val TAILSCALE_IDENTITY = "builtin:tailscale"
const val TAILSCALE_DEVICE_SUFFIX = "-mofo"
const val TAILSCALE_NAME_HINT = "请在本应用内修改设备名。末尾的 -mofo 用于识别远程设备，请勿在 Tailscale 管理后台移除此后缀，否则设备会从列表中消失。"

fun tailscaleHostname(value: String): String {
    var base = value.trim()
    if (base.isEmpty()) return ""
    while (base.endsWith(TAILSCALE_DEVICE_SUFFIX, ignoreCase = true)) base = base.dropLast(TAILSCALE_DEVICE_SUFFIX.length)
    val bytes = base.encodeToByteArray()
    val limit = 63 - TAILSCALE_DEVICE_SUFFIX.length
    if (bytes.size > limit) {
        var end = limit
        while (end > 0 && (bytes[end].toInt() and 0xc0) == 0x80) end--
        base = bytes.copyOf(end).decodeToString()
    }
    return base.trimEnd('-').ifEmpty { "oreach" } + TAILSCALE_DEVICE_SUFFIX
}

private val ornovaDeviceIdPattern = Regex("[0-9a-f]{64}")
internal fun String.isOrnovaDeviceId() = ornovaDeviceIdPattern.matches(this)

data class TailscalePeer(val id: String, val name: String, val addresses: List<String>, val online: Boolean,
    val path: String, val latency: LatencySample?, val targetIp: String?, val sameAccount: Boolean? = null,
    val ornovaDeviceId: String? = null, val os: String = "")

data class TailscaleState(
    val initialized: Boolean = false, val loggedIn: Boolean = false, val displayName: String = "",
    val loginUrl: String? = null, val backendState: String = "未初始化", val addresses: List<String> = emptyList(),
    val peers: List<TailscalePeer> = emptyList(), val loginAt: Long = 0, val busy: Boolean = false, val notice: Notice? = null,
    val selfId: String? = null, val selfName: String? = null,
    val reconnecting: Boolean = false,
) {
    val ready: Boolean get() = loggedIn && !reconnecting

    internal fun hasNodeIdentity(peer: TailscalePeer): Boolean = !selfId.isNullOrBlank() && peer.id.isNotBlank() &&
        addresses.any { it.isNotBlank() } && peer.addresses.any { it.isNotBlank() }

    // 映射仅来自本机引擎验证过的快照。重连时可保留展示，连接能力始终另查当前节点和线路。
    internal fun verifiedDeviceId(peer: TailscalePeer): String? = peer.ornovaDeviceId?.takeIf {
        loggedIn && peer.sameAccount == true && hasNodeIdentity(peer) && it.isOrnovaDeviceId()
    }

    // 同一快照内的本机地址只用于防止自控，不参与跨来源合并。
    internal fun isSelfPeer(peer: TailscalePeer): Boolean = peer.id == selfId ||
        peer.addresses.any { it.isNotBlank() && it in addresses }

    val identityKnown: Boolean get() = loggedIn || (initialized && !reconnecting)
    val identity: LoginIdentity? get() = if (loggedIn && displayName.isNotBlank())
        LoginIdentity(TAILSCALE_IDENTITY, IdentitySource.Tailscale, "内置 Tailscale", displayName, "", loginAt) else null
}

internal fun JsonObject.stringList(key: String): List<String> = (get(key) as? JsonArray ?: throw InputFailure("invalid_response"))
    .map { (it as? kotlinx.serialization.json.JsonPrimitive)?.content ?: throw InputFailure("invalid_response") }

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
    val peers = (value["peers"] as? JsonArray ?: throw InputFailure("invalid_response")).mapNotNull {
        val peer = it as? JsonObject ?: throw InputFailure("invalid_response")
        val hostname = peer.requiredText("name")
        if (!hostname.removeSuffix(".").endsWith(TAILSCALE_DEVICE_SUFFIX, ignoreCase = true)) return@mapNotNull null
        val id = peer.requiredText("id")
        TailscalePeer(id, hostname, peer.stringList("addresses"), peer.flag("online"),
            peer.requiredText("path"), readMeasurement(peer, LatencyTarget.Device, id), peer.text("target_ip"),
            sameAccount = when (peer["same_account"]) {
                JsonPrimitive(true) -> true
                JsonPrimitive(false) -> false
                else -> null
            },
            ornovaDeviceId = (peer["ornova_device_id"] as? JsonPrimitive)?.takeIf { it.isString }
                ?.content?.takeIf { it.isOrnovaDeviceId() },
            os = peer.text("os").orEmpty())
    }
    val url = value.text("login_url")?.takeIf { it.isNotBlank() }
    if (url != null && !url.startsWith("https://")) throw InputFailure("invalid_response")
    if (!loggedIn && backend !in setOf("NeedsLogin", "NeedsMachineAuth") && !value.flag("login_required")) {
        return previous.copy(initialized = true, reconnecting = true, backendState = backend, loginUrl = null, notice = null)
    }
    return TailscaleState(initialized = true, loggedIn = loggedIn, displayName = name,
        loginUrl = if (loggedIn) null else url, backendState = backend, addresses = value.stringList("local_addresses"),
        selfId = if (loggedIn) (value["self"] as? JsonObject)?.text("id")?.takeIf { it.isNotBlank() } else null,
        selfName = if (loggedIn) (value["self"] as? JsonObject)?.text("name") else null,
        peers = if (loggedIn) peers else emptyList(),
        loginAt = if (loggedIn && previous.loggedIn && previous.displayName == name) previous.loginAt else now)
}
