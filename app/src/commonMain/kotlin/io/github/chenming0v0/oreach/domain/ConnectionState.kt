// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject

enum class LinkPhase(val label: String) {
    Unknown("正在读取引擎"), Idle("等待连接"), Listening("等待对端握手"),
    Connecting("正在验证对端身份"), MediaAuthorized("媒体已授权 · 等待画面"), TransportReady("隧道通路已就绪"), Connected("加密通路已建立"),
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
    val activeRouteId: String? = null,
    val activeProfileId: String? = null,
    val activeSource: String? = null,
    val activePath: String? = null,
    val controlSessionId: String? = null,
    val routeTarget: String? = null,
    val routesBusy: Boolean = false,
    val routeNotice: Notice? = null,
    val probeReply: String? = null,
    val notice: Notice? = null,
    val selectedDevice: SavedDevice? = null,
    val deviceChoices: List<SavedDevice> = emptyList(),
    val authenticatedPeer: AuthenticatedPeer? = null,
    val identityConflict: IdentityConflict? = null,
    val purpose: SessionPurpose = SessionPurpose.Diagnostic,
    val mediaAuthorization: MediaAuthorization? = null,
    val tailnetSession: TailnetMediaSession? = null,
) {
    // Tailnet 使用独立传输，不依赖 Ornova 的 UDP 直连能力。
    val canStart: Boolean get() = info?.capabilities?.let { it["direct_udp"] == true || it["tailscale"] == true } == true &&
        !busy && !routesBusy && phase == LinkPhase.Idle && deviceChoices.isEmpty()

    /** 双端按钮使用同一候选门控；实际请求仍须经过运行时的明确确认和平台校验。 */
    fun canConnectRoute(device: SavedDevice, routeId: String?, nowMillis: Long): Boolean {
        if (!canStart || selectedDevice?.trustKey != device.trustKey || routeTarget != device.id) return false
        return routes.routes.any { route ->
            route.id == routeId && route.targetDeviceId == device.id && route.expiresAt != null &&
                route.usableAt(nowMillis) && route.grant == SessionPurpose.RemoteControl.wire &&
                when (route.source) {
                    RouteSource.Tailscale -> device.profileId == TAILSCALE_IDENTITY && route.profileId == null
                    RouteSource.Official, RouteSource.SelfHosted -> device.profileId != null &&
                        device.profileId != TAILSCALE_IDENTITY && route.profileId == device.profileId
                    RouteSource.Direct -> false
                }
        }
    }
    val canStop: Boolean get() = phase != LinkPhase.Stopping &&
        (busy || (phase != LinkPhase.Idle && phase != LinkPhase.Unknown))
}

internal fun readInfo(json: JsonObject): EngineInfo {
    val flags = json["capabilities"] as? JsonObject ?: throw InputFailure("invalid_response")
    return EngineInfo(
        version = json.requiredText("version"), protocol = json.requiredText("protocol"),
        deviceId = json.requiredText("device_id"), publicKey = json.requiredText("public_key"),
        transport = json.text("transport") ?: "ornova-udp",
        capabilities = listOf("direct_udp", "stun", "backend_api", "route_selection", "device_connect", "control_plane", "tailscale_identity", "tailscale", "media_host", "media_client")
            .associateWith { flags.flag(it) },
    )
}

internal fun ConnectionState.withStatus(json: JsonObject): ConnectionState {
    val rawStatus = json.requiredText("status")
    val next = when (rawStatus) {
        "idle", "closed", "disconnected" -> LinkPhase.Idle
        "listening" -> LinkPhase.Listening
        "connecting", "handshaking", "awaiting_approval", "awaiting_peer", "relay_fallback" -> LinkPhase.Connecting
        "connected" -> LinkPhase.Connected
        "media_authorized" -> LinkPhase.MediaAuthorized
        "transport_ready" -> LinkPhase.TransportReady
        "error", "failed" -> LinkPhase.Failed
        else -> throw InputFailure("invalid_response")
    }
    if (next == LinkPhase.TransportReady && (json.text("source") != "tailscale" || json.text("transport") != "tailscale" ||
        json["media_ready"] != kotlinx.serialization.json.JsonPrimitive(false) || json.text("route_id").isNullOrBlank() || json.text("peer_id").isNullOrBlank())) throw InputFailure("invalid_response")
    val media = if (next == LinkPhase.MediaAuthorized) readMediaAuthorization(json) else null
    val connected = next == LinkPhase.Connected || media != null
    val listening = next == LinkPhase.Listening
    val verified = if (connected) readAuthenticatedPeer(json) else null
    val peer = verified?.deviceId ?: if (next == LinkPhase.TransportReady) json.requiredText("peer_id") else null
    val session = verified?.sessionId
    val sameSession = connected && peer == peerDeviceId && session == sessionId &&
        (authenticatedPeer == null || authenticatedPeer.publicKey == verified?.publicKey)
    return copy(
        phase = next, mediaAuthorization = media, tailnetSession = null,
        activeRouteId = json.text("route_id"), activeProfileId = json.text("profile_id"),
        activeSource = json.text("source"), activePath = json.text("path"),
        controlSessionId = json.text("control_session_id") ?: if (connected) json.text("session_id") else null,
        activity = connectingActivity(rawStatus),
        peerDeviceId = peer,
        sessionId = session,
        authenticatedPeer = if (verified != null && sameSession && verified.publicKey == authenticatedPeer?.publicKey)
            authenticatedPeer else verified,
        invite = if (listening) invite else null,
        address = if (listening) address else null,
        expiresAt = if (listening) expiresAt else null,
        rttMs = if (sameSession) rttMs else null,
        latency = if (sameSession) latency else null,
        activeRouteName = if (connected || next == LinkPhase.TransportReady) activeRouteName ?: if (next == LinkPhase.TransportReady) "Tailscale" else "Ornova 直连" else null,
        probeReply = if (sameSession) probeReply else null,
        notice = (json["error"] as? JsonObject)?.text("code")?.let { noticeForCode(it) }
            ?: json.text("error")?.takeIf { it.isNotBlank() }?.let { noticeFor(Exception(it)) }
            ?: if (next == LinkPhase.Failed) noticeForCode("unavailable") else notice,
    )
}

internal fun connectingActivity(status: String?): String? = when (status) {
    "awaiting_approval" -> "正在与设备建立加密连接"
    "awaiting_peer" -> "等待对端设备响应"
    "relay_fallback" -> "直连超时，正在切换中转连接"
    else -> null
}
