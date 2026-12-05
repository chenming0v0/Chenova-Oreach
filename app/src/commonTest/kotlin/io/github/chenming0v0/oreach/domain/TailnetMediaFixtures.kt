// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.*

internal const val TS_SESSION = "0123456789abcdef0123456789abcdef"
internal const val TS_PEER = "node-peer"
internal const val TS_ROUTE = "ts-media-route"
internal fun tsTunnel() = readTailscale(parseObject(tunnelSnapshot()), TailscaleState(), 1_000_000)

/** 字段和状态来自79 service.Entry/session.view，不生成媒体呈现事件。 */
internal fun tsView(state: String = "pending", role: String = "client", session: String = TS_SESSION,
    route: String = TS_ROUTE, expiry: Long = 1060, revision: ULong = 1u): JsonObject = buildJsonObject {
    put("status", when (state) { "active" -> "media_authorized"; "rejected", "cancelled", "expired", "closed" -> "media_terminated"; else -> "media_pending" })
    put("state", state); put("source", "tailscale"); put("grant", "media_session"); put("session_id", session)
    put("route_id", route); put("peer_id", TS_PEER); put("role", role); put("media_ready", false)
    if (state != "connecting") {
        put("protocol", "oreach-tailnet-media/1"); put("transport", "tailscale"); put("peer_device_id", TS_PEER)
        put("peer_name", "真实Tailnet电脑"); put("revision", JsonPrimitive(revision)); put("generation", 1)
        put("local_generation", 7); put("current_node", "actual-runtime-epoch"); put("local_ip", "100.64.0.1")
        put("peer_ip", "100.64.0.2"); put("expires_at", expiry)
    }
    when (state) {
        "rejected" -> put("error", "authorization_denied"); "expired" -> put("error", "authorization_expired")
        "cancelled" -> put("error", "cancelled"); "closed" -> put("error", "transport_closed")
    }
}
internal fun JsonObject.tsEdit(vararg fields: Pair<String, JsonElement>) = JsonObject(toMutableMap().apply { putAll(fields) })

internal class TailnetTestEngine : EnginePort {
    val calls = mutableListOf<Pair<String, JsonObject>>()
    val sessions = linkedMapOf<String, JsonObject>()
    var info = CONTROL_INFO
    var nextRoute = TS_ROUTE
    var nextSession = TS_SESSION
    var connectReply: JsonObject? = null
    var connectWait: CompletableDeferred<Unit>? = null
    var getWait: CompletableDeferred<Unit>? = null
    var listWait: CompletableDeferred<Unit>? = null
    var listFailure: String? = null
    var actualListening: Boolean? = null
    var cancelBusy = false
    var stopBusy = false
    var listenWait: CompletableDeferred<Unit>? = null
    var listenFailure: String? = null
    var getReply: JsonObject? = null
    var getFailure: String? = null
    var snapshotPhase = "waiting_for_frame"
    override suspend fun request(operation: String, payload: String): String {
        val request = parseObject(payload); calls += operation to request
        return when (operation) {
            "info" -> info
            "status" -> """{"status":"idle"}"""
            "tailscale" -> tunnelSnapshot()
            "routes" -> """{"target_device_id":"node-peer","generated_at":1000000,"routes":[{"route_id":"$nextRoute","target_device_id":"node-peer","source":"tailscale","name":"真实Tailnet电脑","path":"derp","available":true,"expires_at":1030000,"grant":"media_session","latency":{"target":"device","target_id":"node-peer","measurement_state":"unmeasured"}}]}"""
            "connect" -> {
                val value = connectReply ?: tsView("connecting", session = nextSession, route = nextRoute)
                sessions[value.requiredText("session_id")] = value
                connectWait?.await(); value.toString()
            }
            "disconnect" -> { connectWait?.complete(Unit); """{"status":"idle"}""" }
            "tailnet_media" -> when (request.requiredText("op")) {
                "listen" -> {
                    listenWait?.await()
                    listenFailure?.let { throw InputFailure(it) }
                    """{"source":"tailscale","listening":true,"address":"100.64.0.1:46980","protocol":"oreach-tailnet-media/1"}"""
                }
                "sessions" -> {
                    listFailure?.let { throw InputFailure(it) }
                    val result = buildJsonObject {
                        put("source", "tailscale"); put("sessions", JsonArray(sessions.values.toList()))
                        actualListening?.let { put("listening", it); if (it) put("address", "100.64.0.1:46980") }
                    }
                    listWait?.await(); result.toString()
                }
                "get" -> {
                    getFailure?.let { error(it) }
                    val result = getReply ?: sessions.getValue(request.requiredText("session_id"))
                    getWait?.await(); result.toString()
                }
                "accept", "join_same_account", "reject", "cancel" -> {
                    if (request.text("op") == "cancel" && cancelBusy) error("busy")
                    val id = request.requiredText("session_id"); val before = sessions.getValue(id)
                    if (request.text("op") == "cancel" && readTailnetMediaSession(before).terminal) before.toString()
                    else {
                        val next = when (request.text("op")) { "accept", "join_same_account" -> "accepted"; "reject" -> "rejected"; else -> "cancelled" }
                        tsView(next, before.requiredText("role"), id, before.requiredText("route_id"),
                            revision = (before.text("revision")?.toULongOrNull() ?: 0uL) + 1uL).also { sessions[id] = it }.toString()
                    }
                }
                "stop" -> { if (stopBusy) error("busy"); """{"source":"tailscale","stopped":true}""" }
                else -> error("unsupported")
            }
            "media.snapshot" -> {
                val active = sessions.values.last()
                mediaSnapshot(snapshotPhase, role = active.requiredText("role")).tsEdit("context" to mediaContext(active.requiredText("session_id"))).toString()
            }
            "media.events" -> """{"schema_version":1,"events":[],"oldest_seq":0,"latest_seq":0,"next_after_seq":0,"gap":false}"""
            "media.stop" -> { snapshotPhase = "closed"; MEDIA_ACCEPTED }
            else -> error("unsupported")
        }
    }
    override fun shutdown() = Unit
}

internal class TailnetHarness(scope: kotlinx.coroutines.CoroutineScope) {
    val engine = TailnetTestEngine()
    val port = MediaTestPort()
    val media = MediaStore(engine, scope, port)
    var now = 1_000_000L
    val links = ConnectionStore(engine, scope, nowMillis = { now }, media = media)
    fun discover() = links.discoverRoutes(TS_PEER, purpose = SessionPurpose.RemoteControl)
    fun connect() = links.connectTarget(TS_PEER, SessionPurpose.RemoteControl, true, TS_ROUTE)
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun kotlinx.coroutines.test.TestScope.tailnetHarness(): TailnetHarness {
    val harness = TailnetHarness(this)
    harness.links.reload(); testScheduler.runCurrent()
    harness.links.updateRoutes(AccountState(), tsTunnel()); harness.discover(); testScheduler.runCurrent()
    return harness
}
