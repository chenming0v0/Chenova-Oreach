// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CurrentStreamInputQueueTest {
    private class Fixture : UiActions, EnginePort {
        val stream = CurrentStreamControllerFixture()
        override val inputBarrier = CurrentStreamInputBarrier(stream.owner)
        override val state = MutableStateFlow(UiSnapshot(media = MediaUiState(
            authorization = stream.authorization, target = stream.target, phase = MediaPhase.Streaming, firstFrame = true,
            platform = MediaPlatformState(inputAvailable = true, inputEnabled = true))))
        val batches = mutableListOf<JsonObject>()
        val actions = mutableListOf<UiAction>()
        var stops = 0
        val sender = UiInputSender(this, { state.value }, { stops++ }, { inputBarrier })
        override suspend fun request(operation: String, payload: String): String {
            assertEquals("media.input", operation)
            val value = Json.parseToJsonElement(payload).jsonObject; batches += value
            return """{"schema_version":1,"accepted_count":${value.getValue("events").jsonArray.size}}"""
        }
        override fun shutdown() = Unit
        override suspend fun dispatch(action: UiAction): UiResult {
            actions += action
            return if (action is UiAction.SendInput) sender.send(action) else UiResult.Accepted()
        }
        fun action(key: String) = UiAction.SendInput(UiInput.Key(key, true), stream.target, inputBarrier.capture(stream.target))
        val presentation = UiRemotePresentation(UiRemoteSize(1280, 720), UiRemoteInputCapabilities(true, true, true, true, true))
    }

    @Test fun eventQueuedBeforePauseKeepsOldTokenAndCannotReachNewStream() = runTest {
        val f = Fixture(); val old = requireNotNull(f.inputBarrier.capture(f.stream.target))
        val bridge = UiRemoteInputBridge(f, f.stream.authorization.sessionId, 1uL, f.stream.target, this,
            { f.presentation }, { fail(it) })
        bridge.input(RemoteInputEvent.Button(RemoteButton.Keyboard(RemoteKey.A), true))
        val paused = f.inputBarrier.pause(f.stream.target); f.inputBarrier.resume(paused)
        runCurrent()
        assertEquals(old, assertIs<UiAction.SendInput>(f.actions.single()).token)
        assertTrue(f.batches.isEmpty()); assertEquals(0, f.stops)
        bridge.close(); bridge.join()
    }

    @Test fun pausedInputNeverEntersQueueAndStopStillDispatches() = runTest {
        val f = Fixture(); val bridge = UiRemoteInputBridge(f, f.stream.authorization.sessionId, 1uL, f.stream.target, this,
            { f.presentation }, { fail(it) })
        f.inputBarrier.pause(f.stream.target)
        bridge.input(RemoteInputEvent.Button(RemoteButton.Keyboard(RemoteKey.A), true))
        bridge.submit(UiAction.Stop); bridge.close(); bridge.join()
        assertEquals(listOf<UiAction>(UiAction.Stop), f.actions); assertTrue(f.batches.isEmpty())
    }

    @Test fun typedTextRequiresFullReceiptInTheCurrentStreamEpoch() = runTest {
        val fixture = Fixture()
        val bridge = UiRemoteInputBridge(fixture, fixture.stream.authorization.sessionId, 1uL, fixture.stream.target, this,
            { fixture.presentation }, { fail(it) })
        val receipts = mutableListOf<Boolean>()
        bridge.submitText("旧草稿") { receipts.add(it) }
        fixture.inputBarrier.resume(fixture.inputBarrier.pause(fixture.stream.target))
        runCurrent()
        assertEquals(listOf(false), receipts)
        assertTrue(fixture.batches.isEmpty())

        bridge.submitText("重试草稿") { receipts.add(it) }
        runCurrent()
        assertEquals(listOf(false, true), receipts)
        val event = fixture.batches.single().getValue("events").jsonArray.single().jsonObject
        assertEquals("重试草稿", event.getValue("text").jsonPrimitive.content)
        bridge.close(); bridge.join()
    }

    @Test fun freshEpochClearsOldModifiersAndStaleInputsDoNotStopMedia() = runTest {
        val f = Fixture(); val stale = f.action("CTRL")
        assertIs<UiResult.Completed>(f.sender.send(stale))
        val paused = f.inputBarrier.pause(f.stream.target); f.inputBarrier.resume(paused)
        assertIs<UiResult.Completed>(f.sender.send(stale))
        assertIs<UiResult.Completed>(f.sender.send(f.action("C")))
        val modifiers = f.batches.map { it.getValue("events").jsonArray.single().jsonObject.getValue("modifiers").jsonPrimitive.int }
        assertEquals(listOf(2, 0), modifiers); assertEquals(0, f.stops)
    }

    @Test fun pendingAndMissingEvidenceNeverProduceAppliedUiMessage() {
        val pending = CurrentStreamStatus.parse(CurrentStreamContractFixtures.pending)
        assertIs<UiResult.Accepted>(StreamChangeResult.Current(pending.result()).currentStreamUiResult())
        val failed = CurrentStreamStatus.parse(CurrentStreamContractFixtures.failed)
        assertIs<UiResult.Unavailable>(StreamChangeResult.Current(failed.result()).currentStreamUiResult())
        val applied = CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied)
        assertEquals(UiResult.Completed("当前流配置已应用"), StreamChangeResult.Current(applied.result()).currentStreamUiResult())
    }
}
