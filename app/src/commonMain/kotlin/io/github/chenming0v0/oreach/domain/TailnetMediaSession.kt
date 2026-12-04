// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val TAILNET_MEDIA_PORT = 46980

/** connecting及其失败终态来自79的简略Entry，其余状态必须包含完整身份。 */
data class TailnetMediaSession(
    val sessionId: String, val routeId: String, val peerId: String, val role: MediaRole,
    val status: String, val state: String, val revision: ULong? = null, val generation: ULong? = null,
    val identity: TailnetMediaIdentity? = null, val expiresAt: Long? = null, val error: String? = null,
) {
    val terminal: Boolean get() = state in listOf("rejected", "cancelled", "expired", "closed")
    val peerName: String get() = identity?.peerName ?: peerId
    val label: String get() = when (state) {
        "connecting" -> "正在连接伙伴"; "pending" -> if (role == MediaRole.Host) "等待本机接受" else "等待被控端接受"
        "accepted" -> "被控端已接受，正在建立连接"
        "active" -> if (status == "media_authorized") "正在准备远程画面" else "正在登记媒体授权"
        "rejected" -> "已拒绝"; "cancelled" -> "已取消"; "expired" -> "批准已过期"; else -> "会话已关闭"
    }
    fun canDecide(nowSeconds: Long) = role == MediaRole.Host && state == "pending" &&
        status == "media_pending" && identity != null && revision != null && (expiresAt ?: 0) > nowSeconds

    internal fun requireSameBinding(other: TailnetMediaSession) {
        if (sessionId != other.sessionId || routeId != other.routeId || peerId != other.peerId || role != other.role ||
            (generation != null && generation != other.generation) ||
            (identity != null && identity != other.identity)) throw InputFailure("source_mismatch")
    }
    internal fun requireSuccessor(other: TailnetMediaSession) {
        requireSameBinding(other)
        if ((terminal && (other.state != state || other.status != status)) ||
            (revision != null && (other.revision == null || other.revision < revision))) throw InputFailure("stale_generation")
    }
    internal fun authorization(): MediaAuthorization {
        if (status != "media_authorized" || state != "active") throw InputFailure("permission_denied")
        return MediaAuthorization(routeId, "", sessionId, peerId, "", role,
            generation ?: throw InputFailure("invalid_response"), expiresAt ?: throw InputFailure("invalid_response"),
            MediaAuthorizationSource.Tailscale, identity ?: throw InputFailure("invalid_response"))
    }
    internal fun decisionPayload(accept: Boolean): JsonObject = buildJsonObject {
        put("op", if (accept) "accept" else "reject"); put("session_id", sessionId)
        put("expected_revision", JsonPrimitive(revision ?: throw InputFailure("invalid_response")))
        put("expected_peer_id", peerId)
        if (accept) { put("expected_grant", SessionPurpose.RemoteControl.wire); put("user_confirmed", true) }
    }
}

internal fun readTailnetMediaSession(value: JsonObject): TailnetMediaSession {
    if (value.requiredText("source") != "tailscale" || value.requiredText("grant") != "media_session" ||
        value["media_ready"] != JsonPrimitive(false) || "profile_id" in value || "peer_public_key" in value)
        throw InputFailure("source_mismatch")
    val status = value.requiredText("status")
    val state = value.requiredText("state")
    val terminal = state in listOf("rejected", "cancelled", "expired", "closed")
    if (when (status) {
            "media_pending" -> state !in listOf("connecting", "pending", "accepted", "active")
            "media_authorized" -> state != "active"
            "media_terminated" -> !terminal
            else -> true
        }) throw InputFailure("invalid_response")
    val role = when (value.requiredText("role")) {
        "client" -> MediaRole.Client; "host" -> MediaRole.Host; else -> throw InputFailure("invalid_response")
    }
    val peer = value.requiredText("peer_id")
    val full = value.text("protocol") != null
    if (!full && (role != MediaRole.Client || (state != "connecting" && !terminal))) throw InputFailure("invalid_response")
    val identity = if (full) {
        if (value.requiredText("protocol") != "oreach-tailnet-media/1" || value.requiredText("transport") != "tailscale" ||
            value.requiredText("peer_device_id") != peer) throw InputFailure("source_mismatch")
        TailnetMediaIdentity(value.requiredText("current_node"), value.mediaNumber("local_generation"),
            value.requiredText("local_ip"), value.requiredText("peer_ip"), value.requiredText("peer_name"))
    } else null
    return TailnetMediaSession(value.requiredText("session_id"), value.requiredText("route_id"), peer, role, status, state,
        if (full) value.mediaNumber("revision", true) else null, if (full) value.mediaNumber("generation", true) else null,
        identity, if (full) value.integer("expires_at") ?: throw InputFailure("invalid_response") else null,
        value.text("error"))
}

/** 本机已明确同意的本次请求；轮询只能补全这个绑定，不能导入另一份批准。 */
internal class TailnetMediaAttempt(val routeId: String, val peerId: String, val role: MediaRole,
    var view: TailnetMediaSession? = null) {
    var cancelled: Boolean = false
    fun read(value: JsonObject): TailnetMediaSession {
        val next = readTailnetMediaSession(value)
        if (next.routeId != routeId || next.peerId != peerId || next.role != role) throw InputFailure("source_mismatch")
        view?.requireSuccessor(next)
        if (cancelled && !next.terminal) throw InputFailure("cancelled")
        view = next
        return next
    }
}

internal fun ConnectionState.withTailnet(session: TailnetMediaSession): ConnectionState = copy(
    phase = if (session.terminal) LinkPhase.Idle else if (session.status == "media_authorized") LinkPhase.MediaAuthorized else LinkPhase.Connecting,
    purpose = SessionPurpose.RemoteControl, tailnetSession = session,
    mediaAuthorization = if (session.status == "media_authorized") session.authorization() else null,
    sessionId = session.sessionId, peerDeviceId = session.peerId, activeRouteId = session.routeId,
    activeProfileId = null, activeSource = "tailscale", authenticatedPeer = null, controlSessionId = null,
    invite = null, address = null, expiresAt = null, rttMs = null, latency = null, probeReply = null,
    activity = if (session.terminal) null else session.label,
    notice = session.error?.let(::noticeForCode) ?: if (session.terminal) noticeForCode(when (session.state) {
        "rejected" -> "authorization_denied"; "expired" -> "authorization_expired"; "cancelled" -> "cancelled"; else -> "transport_closed"
    }) else null,
)
