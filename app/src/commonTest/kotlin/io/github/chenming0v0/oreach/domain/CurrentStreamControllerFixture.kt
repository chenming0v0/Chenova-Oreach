// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.*
import kotlin.test.*

/** 仅用于控制器合同测试；所有回执是显式测试夹具，不是设备运行证据。 */
internal class CurrentStreamControllerFixture(extraModes: List<StreamMode> = emptyList(), liveBitrate: Boolean = false) {
    val applied = CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied)
    val target = applied.target
    val authorization = MediaAuthorization("route", "profile", applied.sessionId, "peer", "key", MediaRole.Client, 1uL, 9999)
    val owner = StreamConfigurationOwner()
    val start = owner.begin(authorization)
    val initial = requireNotNull(applied.requested).copy(bitrateKbps = 8000u)
    val selected = StreamPreference(bitrateKbps = 14000, qualityPreset = "超清")
    val state get() = owner.streamConfiguration.value
    val calls = mutableListOf<Pair<String, String>>()
    var beforeRequest: suspend (String, String) -> Unit = { _, _ -> }
    var beforeChange: suspend () -> Unit = {}
    var supported = true
    var acceptRelease = true
    var bitrateReply = "applied"
    private var lastBitrate: JsonObject? = null
    var pending = false
    var tamper: (String) -> String = { it }
    var lastChange: String? = null
    var revision = 1
    var displayList: String = "null"
    private var requestCounter = 0
    val transport = object : CurrentStreamTransport {
        override suspend fun request(operation: String, payload: String): String {
            calls += operation to payload
            beforeRequest(operation, payload)
            return when (operation) {
                "media.stream.status" -> if (json(payload)["request_id"] == JsonNull) capability() else response(requireNotNull(lastChange))
                "media.input" -> """{"schema_version":1,"accepted_count":${if (acceptRelease) 1 else 0}}"""
                "media.stream.change" -> { lastChange = payload; beforeChange(); response(payload) }
                "media.bitrate.capability" -> "true"
                "media.bitrate.set", "media.bitrate.status" -> {
                    if (operation == "media.bitrate.set") lastBitrate = json(payload)
                    val sent = requireNotNull(lastBitrate)
                    buildJsonObject {
                        put("request_id", sent.getValue("request_id")); put("stream_revision", sent.getValue("expected_stream_revision"))
                        put("budget_kbps", sent.getValue("options").jsonObject.getValue("bitrate_kbps"))
                        put("status", bitrateReply)
                        if (bitrateReply == "applied") put("encoder_kbps", 6400)
                    }.toString()
                }
                "media.display.list" -> displayList
                "media.display.change" -> {
                    val stream = json(payload).getValue("stream").toString()
                    lastChange = stream
                    beforeChange()
                    response(stream)
                }
                "media.stop" -> """{"schema_version":1,"accepted":true}"""
                else -> error(operation)
            }
        }
    }
    init {
        val modes = listOf(MediaRole.Host, MediaRole.Client).flatMap { role -> (listOf(30, 60).map { StreamMode(1280, 720, it) } + extraModes).map { mode ->
            StreamModeEvidence(mode, "fixture", role,
                StreamModeEvidenceLevel.ConfigureAccepted, "fixture-owner", 1)
        } }
        assertTrue(owner.capabilities(start.key, StreamConfigurationCapability(modes = modes, canConfigureNextStart = true)))
        assertTrue(owner.submitted(start.key, target))
        assertTrue(owner.streaming(start.key, target))
        assertTrue(owner.attachCurrent(start.key, target, 1uL))
        assertTrue(owner.bindCurrentOptions(start.key, initial, liveBitrate))
    }
    fun controller(timeoutMillis: Long = 1000, onDisplayChanged: suspend (MediaTarget, SessionDisplay) -> Unit = { _, _ -> }) =
        CurrentStreamConfigurationController(owner, transport, enabled = true,
            requestId = { (++requestCounter).toString(16).padStart(32, '0') }, timeoutMillis = timeoutMillis, pollMillis = 10,
            onDisplayChanged = onDisplayChanged)

    private fun capability(): String = patch(CurrentStreamContractFixtures.unsupported,
        "request_id" to JsonNull, "outcome" to JsonPrimitive("idle"), "from_stream_revision" to JsonNull,
        "requested" to JsonNull, "error" to JsonNull, "stream_revision" to JsonPrimitive(revision),
        "capability" to buildJsonObject {
            put("control_version", if (supported) 2 else 1); put("route_epoch_version", if (supported) 2 else 1)
            put("can_change_current", supported); put("reason", if (supported) JsonNull else JsonPrimitive("peer_unsupported"))
        })

    private fun response(payload: String): String {
        val request = json(payload)
        val from = request.getValue("expected_stream_revision").jsonPrimitive.int
        val to = from + 1
        val template = if (pending) CurrentStreamContractFixtures.pending else CurrentStreamContractFixtures.applied
        val observed = json(template).getValue("observed").jsonObject.toMutableMap()
        if (!pending) {
            val host = observed.getValue("host").jsonObject.toMutableMap()
            host["session_serial"] = JsonPrimitive(to)
            val options = request.getValue("options").jsonObject
            val dimensions = options.filterKeys { it == "width" || it == "height" }
            val budget = options.getValue("bitrate_kbps").jsonPrimitive.int
            val encoderKbps = budget - 2200
            host["rtsp_budget_kbps"] = JsonPrimitive(budget)
            host["rtsp_encoder_bitrate_kbps"] = JsonPrimitive(encoderKbps)
            for (key in listOf("accepted", "actual")) {
                host[key] = JsonObject(host.getValue(key).jsonObject + dimensions + ("encoder_bitrate_bps" to JsonPrimitive(encoderKbps * 1000)))
            }
            observed["host"] = JsonObject(host)
            val decoder = observed.getValue("decoder").jsonObject.toMutableMap()
            for ((axis, pixels) in dimensions) {
                decoder["coded_$axis"] = pixels
                decoder["visible_$axis"] = pixels
            }
            observed["decoder"] = JsonObject(decoder)
            for (key in listOf("decoder", "first_presented")) {
                observed[key] = JsonObject(observed.getValue(key).jsonObject + ("sink_instance" to JsonPrimitive(to + 10)))
            }
            revision = to
        }
        return tamper(patch(template, "request_id" to request.getValue("request_id"),
            "from_stream_revision" to JsonPrimitive(from), "to_stream_revision" to JsonPrimitive(to),
            "stream_revision" to JsonPrimitive(to), "applied_revision" to if (pending) JsonNull else JsonPrimitive(to),
            "requested" to request.getValue("options"), "observed" to JsonObject(observed)))
    }
    fun operations() = calls.map { it.first }
    companion object {
        fun json(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject
        fun patch(raw: String, vararg changes: Pair<String, JsonElement>): String = JsonObject(json(raw) + changes).toString()
    }
}
