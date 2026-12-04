// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val PEER_KEY_A = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
internal const val PEER_KEY_B = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA"
internal const val PEER_INVITE = "ornova://invite/v1#test-fixture"

internal fun peerReply(id: String = "peer", key: String = PEER_KEY_A, session: String = "session"): String = buildJsonObject {
    put("status", "connected"); put("protocol", "ornova/0.2"); put("transport", "quic-v1")
    put("session_id", session); put("peer_device_id", id); put("peer_public_key", key)
}.toString()

internal class PeerTestEngine : EnginePort {
    val calls = mutableListOf<Pair<String, JsonObject>>()
    var status = """{"status":"idle"}"""
    var connectReply = peerReply()
    var connectFailure: String? = null
    var connectAction: (suspend () -> String)? = null
    override suspend fun request(operation: String, payload: String): String {
        calls += operation to parseObject(payload)
        return when (operation) {
            "info" -> """{"version":"test","protocol":"ornova/0.2","transport":"quic-v1","device_id":"local","public_key":"$PEER_KEY_A","capabilities":{"direct_udp":true}}"""
            "status" -> status
            "disconnect" -> """{"status":"idle"}""".also { status = it }
            "listen" -> """{"status":"listening","invite":"$PEER_INVITE","address":"127.0.0.1:12345","expires_at":5000}""".also { status = it }
            "connect" -> {
                connectFailure?.let { error(it) }
                (connectAction?.invoke() ?: connectReply).also { status = it }
            }
            else -> error("unsupported")
        }
    }
    override fun shutdown() = Unit
    fun payload(operation: String): JsonObject = calls.last { it.first == operation }.second
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.trustConnection(engine: PeerTestEngine, secrets: UiTestSecrets) =
    ConnectionStore(engine, this, secrets, StandardTestDispatcher(testScheduler))
