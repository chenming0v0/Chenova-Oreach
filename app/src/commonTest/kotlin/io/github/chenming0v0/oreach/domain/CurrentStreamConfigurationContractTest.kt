// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.*
import kotlin.test.*

class CurrentStreamConfigurationContractTest {
    @Test fun stoppingSnapshotWithoutChangeRetainsCleanupUntilClosed() {
        val failed = CurrentStreamStatus.parse(CurrentStreamContractFixtures.failed)
        val stopping = failed.copy(outcome = CurrentStreamOutcome.Stopped, requestId = null,
            fromStreamRevision = null, toStreamRevision = null, requested = null,
            missingEvidence = emptyList(), error = null)
        assertIs<CurrentStreamChangeResult.Stopped>(stopping.result())
        assertFails { stopping.copy(cleanupPending = false).result() }
        assertIs<CurrentStreamChangeResult.Stopped>(stopping.copy(phase = CurrentStreamPhase.Closed, cleanupPending = false).result())
        assertFails { stopping.copy(currentStreamUsable = true).result() }
    }

    @Test fun completeDesignExamplesKeepPendingAppliedAndBusinessFailuresDistinct() {
        val pending = CurrentStreamStatus.parse(CurrentStreamContractFixtures.pending)
        assertIs<CurrentStreamChangeResult.Pending>(pending.result())
        assertNull(pending.appliedRevision)
        assertEquals(3, pending.missingEvidence.size)
        val applied = CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied)
        assertTrue(applied.strictApplied())
        assertIs<CurrentStreamChangeResult.Applied>(applied.result())
        assertNull(applied.observed.measured)
        assertEquals(11800000uL, applied.observed.host?.actual?.encoderBitrateBps)
        assertEquals(14000u, applied.requested?.bitrateKbps)
        val failed = assertIs<CurrentStreamChangeResult.Failed>(CurrentStreamStatus.parse(CurrentStreamContractFixtures.failed).result())
        assertEquals("receipt_timeout", failed.error.code)
        assertEquals("awaiting_receipts", failed.error.stage)
        assertEquals("session_stopping", failed.status.capability.reason)
        assertTrue(failed.status.cleanupPending)
        assertFalse(failed.status.currentStreamUsable)
        val unsupported = assertIs<CurrentStreamChangeResult.Unsupported>(CurrentStreamStatus.parse(CurrentStreamContractFixtures.unsupported).result())
        assertEquals("peer_stream_change_unsupported", unsupported.error.code)
        assertTrue(unsupported.status.currentStreamUsable)
    }

    @Test fun everyRequiredFieldAndNullableFieldMustBePresentAtEveryObjectDepth() {
        for (raw in listOf(CurrentStreamContractFixtures.applied, CurrentStreamContractFixtures.failed)) {
            val root = json(raw)
            for ((path, objectValue) in objects(root)) {
                for (field in objectValue.keys) {
                    val missing = replace(root, path, JsonObject(objectValue - field))
                    assertFailsWith<IllegalArgumentException>("缺失 ${path.joinToString(".")}.$field") {
                        CurrentStreamStatus.parse(missing.toString())
                    }
                }
            }
        }
    }

    @Test fun unknownFieldsAreRejectedAtEveryObjectDepth() {
        for (raw in listOf(CurrentStreamContractFixtures.applied, CurrentStreamContractFixtures.failed)) {
            val root = json(raw)
            for ((path, objectValue) in objects(root)) {
                val extra = replace(root, path, JsonObject(objectValue + ("unexpected" to JsonPrimitive(true))))
                assertFailsWith<IllegalArgumentException> { CurrentStreamStatus.parse(extra.toString()) }
            }
        }
    }

    @Test fun wireTypesCannotCoerceStringsBooleansFractionsOrWrongVersions() {
        val root = json(CurrentStreamContractFixtures.applied)
        val mutations = listOf(
            listOf("schema_version") to JsonPrimitive("2"), listOf("schema_version") to JsonPrimitive(1),
            listOf("target", "schema_version") to JsonPrimitive(2), listOf("target", "media_id") to JsonPrimitive("42"),
            listOf("stream_revision") to JsonPrimitive(2.0), listOf("stream_revision") to JsonPrimitive(-1),
            listOf("request_id") to JsonPrimitive(123), listOf("current_stream_usable") to JsonPrimitive("true"),
            listOf("requested", "bitrate_kbps") to JsonPrimitive("14000"),
            listOf("observed", "host", "actual", "fps_den") to JsonPrimitive(true),
            listOf("outcome") to JsonPrimitive("success"), listOf("phase") to JsonPrimitive("streaming"),
            listOf("observed", "decoder", "source") to JsonPrimitive("setup_parameters"),
        )
        for ((path, value) in mutations) {
            assertFailsWith<IllegalArgumentException>(path.toString()) { CurrentStreamStatus.parse(replace(root, path, value).toString()) }
        }
    }

    @Test fun changeAndQuerySerializationMatchTheCompleteDesignAndExplicitNull() {
        val status = CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied)
        val attempt = StreamAttemptKey(status.sessionId, status.target.generation, 7, status.target)
        val key = CurrentStreamKey(attempt, status.target, requireNotNull(status.requestId), 1uL, null)
        val submission = CurrentStreamSubmission(key, requireNotNull(status.requested))
        assertEquals(json(CurrentStreamContractFixtures.change), json(CurrentStreamRequests.change(submission)))
        assertEquals(json(CurrentStreamContractFixtures.query), json(CurrentStreamRequests.status(attempt, status.target, key.requestId)))
        val query = json(CurrentStreamRequests.status(attempt, status.target))
        assertEquals(JsonNull, query.getValue("request_id"))
        assertEquals(setOf("schema_version", "session_id", "target", "request_id"), query.keys)
    }

    @Test fun sessionIdentifiersRemainOpaqueWhileRequestIdsAreLowercaseHex() {
        val applied = json(CurrentStreamContractFixtures.applied)
        val opaque = replace(applied, listOf("session_id"), JsonPrimitive("tailnet/session-测试"))
        val status = CurrentStreamStatus.parse(opaque.toString())
        val attempt = StreamAttemptKey(status.sessionId, 1uL, 1, status.target)
        assertEquals(status.sessionId, json(CurrentStreamRequests.status(attempt, status.target))["session_id"]?.jsonPrimitive?.content)
        for (id in listOf("", "a".repeat(31), "A".repeat(32), "g".repeat(32))) {
            assertFailsWith<IllegalArgumentException> { CurrentStreamKey(attempt, status.target, id, 1uL, null) }
            assertFailsWith<IllegalArgumentException> { CurrentStreamRequests.status(attempt, status.target, id) }
            assertFailsWith<IllegalArgumentException> {
                CurrentStreamStatus.parse(replace(applied, listOf("request_id"), JsonPrimitive(id)).toString())
            }
        }
    }

    @Test fun responseMustMatchFullFrozenSubmissionIdentityAndOptions() {
        val status = CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied)
        val attempt = StreamAttemptKey(status.sessionId, 1uL, 1, status.target)
        val expected = CurrentStreamSubmission(CurrentStreamKey(attempt, status.target, requireNotNull(status.requestId), 1uL, 2uL), requireNotNull(status.requested))
        assertEquals(status, CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied, expected))
        val target = status.target.copy(mediaId = 43uL)
        val generation = status.target.copy(generation = 2uL)
        val others = listOf(
            expected.copy(key = expected.key.copy(attempt = attempt.copy(sessionId = "another-session"))),
            expected.copy(key = expected.key.copy(attempt = attempt.copy(target = target), target = target)),
            expected.copy(key = expected.key.copy(attempt = attempt.copy(authorizationGeneration = 2uL, target = generation), target = generation)),
            expected.copy(key = expected.key.copy(requestId = "b".repeat(32))),
            expected.copy(key = expected.key.copy(fromStreamRevision = 2uL, toStreamRevision = 3uL)),
            expected.copy(key = expected.key.copy(toStreamRevision = 3uL)),
            expected.copy(options = expected.options.copy(bitrateKbps = 8000u)),
        )
        for (other in others) assertFailsWith<IllegalArgumentException> { CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied, other) }
    }

    @Test fun strictAppliedRejectsEveryMissingReceiptAndEveryMissingActualParameter() {
        val root = json(CurrentStreamContractFixtures.applied)
        val paths = listOf("host", "decoder", "first_presented").map { listOf("observed", it) } +
            listOf("width", "height", "fps_num", "fps_den", "encoder_bitrate_bps").map { listOf("observed", "host", "actual", it) }
        for (path in paths) {
            assertFailsWith<IllegalArgumentException>(path.toString()) { CurrentStreamStatus.parse(replace(root, path, JsonNull).toString()) }
        }
        val status = CurrentStreamStatus.parse(root.toString())
        assertFalse(status.copy(observed = status.observed.copy(host = null)).strictApplied())
        assertFalse(status.copy(requestId = "invalid").strictApplied())
    }

    @Test fun acceptedCannotFillAbsentActualAndAndroidCanReportExplicitNulls() {
        val applied = json(CurrentStreamContractFixtures.applied)
        var root = replace(json(CurrentStreamContractFixtures.pending), listOf("observed"), applied.getValue("observed"))
        root = replace(root, listOf("observed", "host", "source"), JsonPrimitive("mediacodec_output_format"))
        root = replace(root, listOf("observed", "host", "probe_round"), JsonNull)
        root = replace(root, listOf("observed", "host", "actual", "fps_num"), JsonNull)
        root = replace(root, listOf("observed", "host", "actual", "encoder_bitrate_bps"), JsonNull)
        val pending = CurrentStreamStatus.parse(root.toString())
        assertEquals(30, pending.observed.host?.accepted?.fps)
        assertNull(pending.observed.host?.actual?.fpsNum)
        assertNull(pending.observed.host?.actual?.encoderBitrateBps)
        assertFalse(pending.strictApplied())
        assertIs<CurrentStreamChangeResult.Pending>(pending.result())
    }

    @Test fun strictAppliedRequiresExactRationalTargetsAndMatchingPresentedFrame() {
        val root = json(CurrentStreamContractFixtures.applied)
        val mutations = listOf(
            listOf("observed", "host", "actual", "width") to 1920,
            listOf("observed", "host", "actual", "fps_num") to 29,
            listOf("observed", "host", "actual", "encoder_bitrate_bps") to 14000000,
            listOf("observed", "host", "accepted", "fps") to 60,
            listOf("observed", "host", "rtsp_budget_kbps") to 8000,
            listOf("observed", "decoder", "visible_width") to 1278,
            listOf("observed", "first_presented", "sink_instance") to 13,
            listOf("observed", "first_presented", "decoder_serial") to 2,
            listOf("observed", "first_presented", "frame_index") to 4,
            listOf("observed", "first_presented", "pts_us") to 100001,
        )
        for ((path, value) in mutations) assertFailsWith<IllegalArgumentException>(path.toString()) {
            CurrentStreamStatus.parse(replace(root, path, JsonPrimitive(value)).toString())
        }
        val rational = replace(replace(root, listOf("observed", "host", "actual", "fps_num"), JsonPrimitive(30000)),
            listOf("observed", "host", "actual", "fps_den"), JsonPrimitive(1000))
        assertTrue(CurrentStreamStatus.parse(rational.toString()).strictApplied())
        assertFailsWith<IllegalArgumentException> {
            CurrentStreamStatus.parse(replace(rational, listOf("observed", "host", "actual", "fps_den"), JsonPrimitive(1001)).toString())
        }
    }

    @Test fun measuredThroughputIsSeparateAndMustBelongToCurrentRevision() {
        val root = json(CurrentStreamContractFixtures.applied)
        val measured = json("""{"stream_revision":2,"frames":60,"window_us":4000000,"presented_fps":15.0}""")
        val status = CurrentStreamStatus.parse(replace(root, listOf("observed", "measured"), measured).toString())
        assertTrue(status.strictApplied())
        assertEquals(15.0, status.observed.measured?.presentedFps)
        assertEquals(30, status.observed.host?.accepted?.fps)
        assertFailsWith<IllegalArgumentException> {
            CurrentStreamStatus.parse(replace(root, listOf("observed", "measured"),
                replace(measured, listOf("stream_revision"), JsonPrimitive(1))).toString())
        }
    }

    @Test fun inconsistentOutcomeRevisionAndStoppingFlagsCannotBecomeSuccess() {
        val root = json(CurrentStreamContractFixtures.applied)
        val mutations = listOf(
            listOf("applied_revision") to JsonPrimitive(1), listOf("to_stream_revision") to JsonPrimitive(1),
            listOf("stream_revision") to JsonPrimitive(3), listOf("cleanup_pending") to JsonPrimitive(true),
            listOf("remaining_ms") to JsonPrimitive(100), listOf("current_stream_usable") to JsonPrimitive(false),
            listOf("phase") to JsonPrimitive("stopping"), listOf("outcome") to JsonPrimitive("pending"),
        )
        for ((path, value) in mutations) assertFailsWith<IllegalArgumentException> {
            CurrentStreamStatus.parse(replace(root, path, value).toString())
        }
    }

    @Test fun idleStoppedAndUnknownBusinessErrorsKeepTheirExplicitOutcome() {
        val unsupported = CurrentStreamStatus.parse(CurrentStreamContractFixtures.unsupported)
        val idle = unsupported.copy(requestId = null, fromStreamRevision = null, requested = null,
            outcome = CurrentStreamOutcome.Idle, error = null)
        assertIs<CurrentStreamChangeResult.Idle>(idle.result())
        val stopped = idle.copy(outcome = CurrentStreamOutcome.Stopped, phase = CurrentStreamPhase.Closed, currentStreamUsable = false)
        assertIs<CurrentStreamChangeResult.Stopped>(stopped.result())
        val rejected = unsupported.copy(outcome = CurrentStreamOutcome.Rejected,
            error = CurrentStreamError("future_business_rejection", "validate", "引擎明确拒绝了请求", false))
        assertIs<CurrentStreamChangeResult.Rejected>(rejected.result())
        assertFalse(rejected.strictApplied())
        assertEquals("future_business_rejection", rejected.error?.code)
    }

    @Test fun unsignedIdentifiersRoundTripBeyondSignedLongWithoutPrecisionLoss() {
        val target = MediaTarget(ULong.MAX_VALUE, ULong.MAX_VALUE)
        val attempt = StreamAttemptKey("opaque-session", target.generation, 1, target)
        val key = CurrentStreamKey(attempt, target, "a".repeat(32), ULong.MAX_VALUE - 1uL, ULong.MAX_VALUE)
        val options = requireNotNull(CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied).requested)
        val payload = json(CurrentStreamRequests.change(CurrentStreamSubmission(key, options)))
        assertEquals(ULong.MAX_VALUE.toString(), payload.getValue("target").jsonObject.getValue("media_id").jsonPrimitive.content)
        assertFalse(payload.getValue("expected_stream_revision").jsonPrimitive.isString)
    }

    @Test fun unsignedPtsAndZeroFrameIndexMatchTheRustAndNativeContract() {
        var root = json(CurrentStreamContractFixtures.applied)
        val maximum = Json.parseToJsonElement(ULong.MAX_VALUE.toString())
        for (part in listOf("decoder", "first_presented")) {
            root = replace(root, listOf("observed", part, "pts_us"), maximum)
            root = replace(root, listOf("observed", part, "frame_index"), JsonPrimitive(0))
        }
        root = replace(root, listOf("observed", "host", "first_idr_pts_us"), maximum)
        val status = CurrentStreamStatus.parse(root.toString())
        assertTrue(status.strictApplied())
        assertEquals(ULong.MAX_VALUE, status.observed.decoder?.ptsUs)
        assertEquals(ULong.MAX_VALUE, status.observed.firstPresented?.ptsUs)
        assertEquals(ULong.MAX_VALUE, status.observed.host?.firstIdrPtsUs)
        assertEquals(0uL, status.observed.decoder?.frameIndex)
        for (part in listOf("decoder", "first_presented")) {
            assertFailsWith<IllegalArgumentException> {
                CurrentStreamStatus.parse(replace(root, listOf("observed", part, "pts_us"), JsonPrimitive(-1)).toString())
            }
        }
    }

    private fun json(raw: String) = Json.parseToJsonElement(raw).jsonObject
    private fun objects(value: JsonObject, path: List<String> = emptyList()): List<Pair<List<String>, JsonObject>> =
        listOf(path to value) + value.entries.flatMap { (name, child) -> if (child is JsonObject) objects(child, path + name) else emptyList() }

    private fun replace(root: JsonObject, path: List<String>, value: JsonElement): JsonObject {
        if (path.isEmpty()) return value.jsonObject
        val name = path.first()
        return JsonObject(root + (name to if (path.size == 1) value else replace(root.getValue(name).jsonObject, path.drop(1), value)))
    }
}
