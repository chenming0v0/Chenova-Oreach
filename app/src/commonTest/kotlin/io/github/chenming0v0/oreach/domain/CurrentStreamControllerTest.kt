// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CurrentStreamControllerTest {
    @Test fun unsupportedPeerOnlyQueriesWithoutPausingOrReleasing() = runTest {
        val f = CurrentStreamControllerFixture(); f.supported = false
        val controller = f.controller(); val barrier = requireNotNull(controller.inputBarrier)
        val token = barrier.capture(f.target)
        assertIs<StreamChangeResult.Unsupported>(controller.changeCurrent(f.target, f.selected))
        assertEquals(listOf("media.stream.status"), f.operations())
        assertEquals(token, barrier.capture(f.target)); assertNull(f.state.currentChange)
    }

    @Test fun twoChangesRequireNewReceiptsAndKeepInitialAndNextPreferences() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        for (value in listOf(f.selected, StreamPreference())) {
            val answer = assertIs<StreamChangeResult.Current>(controller.changeCurrent(f.target, value))
            assertIs<CurrentStreamChangeResult.Applied>(answer.result)
            assertEquals(value.bitrateKbps.toUInt(), f.state.currentStream?.options?.bitrateKbps)
        }
        assertEquals(3uL, f.state.currentStream?.streamRevision)
        assertEquals(8000, f.state.submittedPreference?.bitrateKbps)
        assertEquals(StreamPreference(), f.state.nextPreference)
        assertEquals(listOf("media.stream.status", "media.input", "media.stream.change").let { it + it }, f.operations())
        assertNotNull(controller.inputBarrier?.capture(f.target)); assertNull(f.state.confirmed)
    }

    @Test fun freezesClickedOptionsBeforeCapabilityAwaitWhileSaveNextStaysIndependent() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        val release = CompletableDeferred<Unit>()
        f.beforeRequest = { op, _ -> if (op == "media.stream.status") release.await() }
        val job = async { controller.changeCurrent(f.target, f.selected) }; runCurrent()
        assertIs<StreamChangeResult.SavedForNextStart>(controller.saveNextStart(StreamPreference(fps = 60)))
        release.complete(Unit); assertIs<StreamChangeResult.Current>(job.await())
        val options = CurrentStreamControllerFixture.json(requireNotNull(f.lastChange)).getValue("options").jsonObject
        assertEquals(30, options.getValue("fps").jsonPrimitive.int)
        assertEquals(14000, options.getValue("bitrate_kbps").jsonPrimitive.int)
        assertEquals(60, f.state.nextPreference.fps)
    }

    @Test fun changedOwnerDuringCapabilityAwaitCannotPauseOrSubmit() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        f.beforeRequest = { op, _ -> if (op == "media.stream.status") f.owner.retireCurrent(f.start.key) }
        assertIs<StreamChangeResult.Failed>(controller.changeCurrent(f.target, f.selected))
        assertEquals(listOf("media.stream.status"), f.operations()); assertNull(f.state.currentChange)
    }

    @Test fun pendingPollingBindsOriginalRequestAndRejectsDuplicateClicks() = runTest {
        val f = CurrentStreamControllerFixture(); f.pending = true
        val controller = f.controller(); val job = async { controller.changeCurrent(f.target, f.selected) }
        runCurrent()
        assertTrue(requireNotNull(f.state.currentChange).pending)
        assertNull(controller.inputBarrier?.capture(f.target))
        assertIs<StreamChangeResult.Failed>(controller.changeCurrent(f.target, f.selected))
        f.pending = false; advanceTimeBy(10); runCurrent()
        assertIs<StreamChangeResult.Current>(job.await())
        assertEquals(1, f.operations().count { it == "media.stream.change" })
        val query = CurrentStreamControllerFixture.json(f.calls.last().second)
        assertEquals(CurrentStreamControllerFixture.json(requireNotNull(f.lastChange))["request_id"], query["request_id"])
    }

    @Test fun prepareRejectionRestoresNewInputEpochWithoutStopping() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        val before = controller.inputBarrier?.capture(f.target)
        f.tamper = { raw ->
            val request = CurrentStreamControllerFixture.json(raw)
            CurrentStreamControllerFixture.patch(CurrentStreamContractFixtures.unsupported,
                "request_id" to request.getValue("request_id"), "outcome" to JsonPrimitive("rejected"))
        }
        val result = assertIs<StreamChangeResult.Current>(controller.changeCurrent(f.target, f.selected))
        assertIs<CurrentStreamChangeResult.Rejected>(result.result)
        assertFalse(f.operations().contains("media.stop")); assertEquals(1uL, f.state.currentStream?.streamRevision)
        assertNotNull(controller.inputBarrier?.capture(f.target)); assertNotEquals(before, controller.inputBarrier?.capture(f.target))
    }

    @Test fun missingActualEvidenceCannotApplyAndRequestsOriginalStop() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        f.tamper = { raw ->
            val observed = CurrentStreamControllerFixture.json(raw).getValue("observed").jsonObject
            CurrentStreamControllerFixture.patch(raw, "observed" to JsonObject(observed + ("decoder" to JsonNull)))
        }
        assertIs<StreamChangeResult.Failed>(controller.changeCurrent(f.target, f.selected))
        assertEquals("media.stop", f.operations().last()); assertTrue(f.state.currentStreamRetired)
        assertNotNull(f.state.currentChange?.localFailure); assertNull(f.state.currentChange?.status)
        assertNull(controller.inputBarrier?.capture(f.target))
    }

    @Test fun timeoutAfterSubmissionStopsInsteadOfRestoringUnknownStream() = runTest {
        val f = CurrentStreamControllerFixture(); f.pending = true
        val controller = f.controller(timeoutMillis = 50)
        assertIs<StreamChangeResult.Failed>(controller.changeCurrent(f.target, f.selected))
        assertTrue(f.state.currentStreamRetired); assertEquals("media.stop", f.operations().last())
        assertFalse(requireNotNull(f.state.currentChange).pending)
    }

    @Test fun cancellationDuringSubmissionStopsAndPropagatesCancellation() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        f.beforeChange = { awaitCancellation() }
        val job = launch { controller.changeCurrent(f.target, f.selected) }; runCurrent(); job.cancelAndJoin()
        assertTrue(job.isCancelled); assertEquals("media.stop", f.operations().last())
        assertTrue(f.state.currentStreamRetired); assertNotNull(f.state.currentChange?.localFailure)
    }

    @Test fun partialInputReleaseStopsBeforeAnyChangeRequest() = runTest {
        val f = CurrentStreamControllerFixture(); f.acceptRelease = false
        assertIs<StreamChangeResult.Failed>(f.controller().changeCurrent(f.target, f.selected))
        assertEquals(listOf("media.stream.status", "media.input", "media.stop"), f.operations())
    }

    @Test fun staleReplyCannotStopReplacementOwner() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        f.beforeChange = {
            f.owner.closed(f.start.key)
            f.owner.begin(f.authorization.copy(sessionId = "replacement", generation = 2uL))
        }
        assertIs<StreamChangeResult.Failed>(controller.changeCurrent(f.target, f.selected))
        assertFalse(f.operations().contains("media.stop")); assertEquals("replacement", f.state.attempt?.sessionId)
        assertNull(f.state.currentChange)
    }
}
