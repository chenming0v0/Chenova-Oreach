// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteDiscoveryUnmeasuredLatencyTest {
    @Test fun unmeasuredRelayWithoutTargetKeepsBothCandidates() {
        val routes = readBatch(relayLatency())

        assertEquals(listOf("relay-opaque", "direct-opaque"), routes.map { it.id })
        assertTrue(routes.all { it.usableAt(1_000_000L) && it.grant == SessionPurpose.RemoteControl.wire })
        assertNull(routes[0].latency)
        assertEquals(CONTROL_PROFILE.url, routes[1].latency?.targetId)
        assertEquals(31.5, routes[1].latency?.milliseconds)
    }

    @Test fun explicitUnmeasuredTargetMustStillBeValidAndMatch() {
        assertNull(readBatch(relayLatency(JsonPrimitive(CONTROL_PEER))).first().latency)
        assertEquals("source_mismatch", readFailure(relayLatency(JsonPrimitive("other-device"))))
        assertEquals("invalid_response", readFailure(relayLatency(JsonNull)))
        assertEquals("invalid_response", readFailure(relayLatency(JsonPrimitive(""))))
    }

    @Test fun measuredSamplesStillRequireTargetAndCandidatesStillRequireGrant() {
        val measured = parseObject("""{"target":"device","measurement_state":"success","rtt_ms":32,"measured_at":1000000}""")
        assertEquals("invalid_response", readFailure(measured))
        assertEquals("invalid_response", readFailure(relayLatency(), grant = SessionPurpose.Diagnostic.wire))
    }

    private fun relayLatency(target: JsonElement? = null) = buildJsonObject {
        put("target", "device")
        put("measurement_state", "unmeasured")
        put("rtt_ms", JsonNull)
        if (target != null) put("target_id", target)
    }

    private fun readFailure(latency: JsonObject, grant: String = SessionPurpose.RemoteControl.wire) =
        assertFailsWith<InputFailure> { readBatch(latency, grant) }.code

    private fun readBatch(latency: JsonObject, grant: String = SessionPurpose.RemoteControl.wire) = readRoutes(
        parseObject("""
            {"target_device_id":"$CONTROL_PEER","generated_at":1000000,"routes":[
              {"route_id":"relay-opaque","target_device_id":"$CONTROL_PEER","source":"self_hosted",
               "profile_id":"${CONTROL_PROFILE.id}","path":"relay-quic","available":true,"expires_at":1030000,
               "grant":"$grant","latency":$latency},
              {"route_id":"direct-opaque","target_device_id":"$CONTROL_PEER","source":"self_hosted",
               "profile_id":"${CONTROL_PROFILE.id}","path":"direct-quic","available":true,"expires_at":1030000,
               "grant":"media_session","latency":{"target":"server","target_id":"${CONTROL_PROFILE.url}",
               "measurement_state":"success","rtt_ms":31.5,"measured_at":1000000}}
            ]}
        """.trimIndent()),
        CONTROL_PEER, listOf(CONTROL_PROFILE), tailscaleLoggedIn = false, purpose = SessionPurpose.RemoteControl,
    )
}
