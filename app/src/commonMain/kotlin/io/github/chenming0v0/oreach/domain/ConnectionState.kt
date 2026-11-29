// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject

enum class LinkPhase(val label: String) {
    Unknown("正在读取引擎"), Idle("等待连接"), Listening("等待对端握手"),
    Connecting("正在验证对端身份"), Connected("加密通路已建立"),
    Stopping("正在停止连接"), Failed("连接状态异常"),
}

data class EngineInfo(
    val version: String,
    val protocol: String,
    val deviceId: String,
    val publicKey: String,
    val capabilities: Map<String, Boolean>,
    val transport: String = "ornova-udp",
)

data class ConnectionState(
    val info: EngineInfo? = null,
    val phase: LinkPhase = LinkPhase.Unknown,
    val busy: Boolean = false,
    val activity: String? = null,
    val invite: String? = null,
    val address: String? = null,
    val expiresAt: String? = null,
    val sessionId: String? = null,
    val peerDeviceId: String? = null,
    val rttMs: Double? = null,
    val latency: LatencySample? = null,
    val routes: RouteSelection = RouteSelection(),
    val activeRouteName: String? = null,
    val probeReply: String? = null,
    val notice: Notice? = null,
    val selectedDevice: SavedDevice? = null,
    val deviceChoices: List<SavedDevice> = emptyList(),
    val authenticatedPeer: AuthenticatedPeer? = null,
    val pairingConflict: PairingConflict? = null,
    val repairConfirmation: Boolean = false,
    val repairAuthorized: Boolean = false,
) {
    val canStart: Boolean get() = info?.capabilities?.get("direct_udp") == true &&
        !busy && phase == LinkPhase.Idle && deviceChoices.isEmpty()
    val canStop: Boolean get() = phase != LinkPhase.Stopping &&
        (busy || (phase != LinkPhase.Idle && phase != LinkPhase.Unknown))
}

internal fun readInfo(json: JsonObject): EngineInfo {
    val flags = json["capabilities"] as? JsonObject ?: throw InputFailure("invalid_response")
    return EngineInfo(
        version = json.requiredText("version"), protocol = json.requiredText("protocol"),
        deviceId = json.requiredText("device_id"), publicKey = json.requiredText("public_key"),
        transport = json.text("transport") ?: "ornova-udp",
        capabilities = listOf("direct_udp", "stun", "backend_api", "tailscale", "media_host", "media_client")
            .associateWith { flags.flag(it) },
    )
}

internal fun ConnectionState.withStatus(json: JsonObject): ConnectionState {
    val next = when (json.requiredText("status")) {
        "idle", "closed", "disconnected" -> LinkPhase.Idle
        "listening" -> LinkPhase.Listening
        "connecting", "handshaking" -> LinkPhase.Connecting
        "connected" -> LinkPhase.Connected
        "error", "failed" -> LinkPhase.Failed
        else -> throw InputFailure("invalid_response")
    }
    val connected = next == LinkPhase.Connected
    val listening = next == LinkPhase.Listening
    val verified = if (connected) readAuthenticatedPeer(json) else null
    val peer = verified?.deviceId
    val session = verified?.sessionId
    val sameSession = connected && peer == peerDeviceId && session == sessionId &&
        (authenticatedPeer == null || authenticatedPeer.publicKey == verified?.publicKey)
    return copy(
        phase = next,
        peerDeviceId = peer,
        sessionId = session,
        authenticatedPeer = if (verified != null && sameSession && verified.publicKey == authenticatedPeer?.publicKey)
            authenticatedPeer else verified,
        invite = if (listening) invite else null,
        address = if (listening) address else null,
        expiresAt = if (listening) expiresAt else null,
        rttMs = if (sameSession) rttMs else null,
        latency = if (sameSession) latency else null,
        activeRouteName = if (connected) activeRouteName ?: "Ornova 直连" else null,
        probeReply = if (sameSession) probeReply else null,
        notice = (json["error"] as? JsonObject)?.text("code")?.let { noticeForCode(it) }
            ?: json.text("error")?.takeIf { it.isNotBlank() }?.let { noticeFor(Exception(it)) }
            ?: if (next == LinkPhase.Failed) noticeForCode("unavailable") else notice,
    )
}
