// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.remotemount

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteMountInputTest {
    private val target = MediaTarget(10u, 7u)
    private val auth = MediaAuthorization("route", "profile", "session", "peer", "public", MediaRole.Client, 7u, Long.MAX_VALUE)
    private val ready = UiSnapshot(media = MediaUiState(authorization = auth, target = target,
        phase = MediaPhase.Streaming, firstFrame = true, platform = MediaPlatformState(inputAvailable = true, inputEnabled = true)))
    private val config = UiRemotePresentation(UiRemoteSize(1920, 1080), UiRemoteInputCapabilities(true, true, true, true, true))
    private class Engine : EnginePort {
        val requests = mutableListOf<JsonObject>()
        var pause: CompletableDeferred<Unit>? = null
        var fail = false
        override suspend fun request(operation: String, payload: String): String {
            assertEquals("media.input", operation)
            val json = Json.parseToJsonElement(payload).jsonObject
            requests += json
            pause?.await()
            check(!fail) { "迟到失败" }
            return """{"schema_version":1,"accepted_count":${json.getValue("events").jsonArray.size}}"""
        }
        override fun shutdown() = Unit
    }
    private inner class Actions(val engine: Engine = Engine()) : UiActions {
        override val state = MutableStateFlow(ready)
        val actions = mutableListOf<UiAction>()
        var stops = 0
        val sender = UiInputSender(engine, { state.value }) { stops++ }
        override suspend fun dispatch(action: UiAction): UiResult {
            actions += action
            return when (action) {
                is UiAction.SendInput -> sender.send(action)
                is UiAction.SetInputEnabled -> {
                    state.value = state.value.copy(media = state.value.media.copy(platform = state.value.media.platform.copy(inputEnabled = action.enabled)))
                    UiResult.Completed("已确认")
                }
                UiAction.Stop -> { stops++; UiResult.Accepted() }
                else -> UiResult.Accepted()
            }
        }
    }
    @Test fun mapsAllPhysicalKeysAndOnlyMeasuredRelativeDimensions() {
        RemoteKey.entries.forEach { key ->
            val event = RemoteInputEvent.Button(RemoteButton.Keyboard(key), true)
            val mapped = assertIs<UiInput.Key>(remoteUiInput(event, config.input, config.size))
            assertEquals(key.name, mapped.code); assertNotNull(uiVirtualKey(mapped.code))
        }
        assertEquals(UiInput.RelativePointer(192, -216), remoteUiInput(RemoteInputEvent.RelativePointer(0.1f, -0.2f), config.input, config.size))
        assertNull(remoteUiInput(RemoteInputEvent.RelativePointer(0.1f, 0.2f), config.input, null))
        assertNull(remoteUiInput(RemoteInputEvent.Text("a"), UiRemoteInputCapabilities(), null))
        assertEquals(UiInput.MouseButton("right", false), remoteUiInput(RemoteInputEvent.Button(RemoteButton.Mouse(RemoteMouseButton.RIGHT), false), UiRemoteInputCapabilities(), null))
    }
    @Test fun stableSinkSendsInOrderAndReleasesBeforeDisabling() = runTest {
        val actions = Actions(); val failures = mutableListOf<String>()
        val bridge = UiRemoteInputBridge(actions, "session", auth.generation, target, this, { config }, failures::add)
        val sink = bridge.input
        sink(RemoteInputEvent.Button(RemoteButton.Keyboard(RemoteKey.CTRL), true))
        sink(RemoteInputEvent.Button(RemoteButton.Keyboard(RemoteKey.C), true))
        bridge.submit(UiAction.SetInputEnabled(false))
        bridge.close(); bridge.join()
        assertSame(sink, bridge.input)
        val kinds = actions.engine.requests.flatMap { it.getValue("events").jsonArray }.map { it.jsonObject.getValue("kind").jsonPrimitive.content }
        assertEquals(listOf("key", "key", "release_all"), kinds)
        assertTrue(actions.actions.indexOfFirst { it is UiAction.SendInput && it.input == UiInput.ReleaseAll } < actions.actions.indexOfFirst { it is UiAction.SetInputEnabled })
        assertFalse(actions.state.value.inputAllowed); assertTrue(failures.isEmpty())
    }
    @Test fun queuedOldTargetAndOldReleaseNeverReachReplacementSession() = runTest {
        val actions = Actions()
        val bridge = UiRemoteInputBridge(actions, "session", auth.generation, target, this, { config }) { fail(it) }
        bridge.input(RemoteInputEvent.Button(RemoteButton.Keyboard(RemoteKey.A), true))
        actions.state.value = ready.copy(media = ready.media.copy(authorization = auth.copy(sessionId = "replacement", generation = 8u), target = MediaTarget(11u, 8u)))
        bridge.close(); bridge.join()
        assertTrue(actions.actions.isEmpty()); assertTrue(actions.engine.requests.isEmpty()); assertEquals(0, actions.stops)
    }
    @Test fun pendingTargetCallbackCannotStopNewAuthorizationGeneration() = runTest {
        val actions = Actions(); actions.state.value = ready.copy(media = ready.media.copy(target = null))
        val bridge = UiRemoteInputBridge(actions, "session", auth.generation, null, this, { config }) { fail(it) }
        bridge.submit(UiAction.Stop)
        actions.state.value = ready.copy(media = ready.media.copy(authorization = auth.copy(generation = 8u), target = MediaTarget(11u, 8u)))
        bridge.close(); bridge.join()
        assertTrue(actions.actions.isEmpty()); assertEquals(0, actions.stops)
    }
    @Test fun viewAuthorizationBlocksUiEventsAtActualSender() = runTest {
        val actions = Actions(); actions.state.value = ready.copy(mode = UiSessionMode.View)
        val failures = mutableListOf<String>()
        val bridge = UiRemoteInputBridge(actions, "session", auth.generation, target, this, { config }, failures::add)
        bridge.input(RemoteInputEvent.Text("不应发送")); bridge.close(); bridge.join()
        assertTrue(actions.engine.requests.isEmpty()); assertTrue(failures.isNotEmpty())
    }
    @Test fun replacementDuringReleaseCannotReceiveQueuedStop() = runTest {
        val actions = Actions()
        val bridge = UiRemoteInputBridge(actions, "session", auth.generation, target, this, { config }) { fail(it) }
        bridge.input(RemoteInputEvent.Button(RemoteButton.Keyboard(RemoteKey.CTRL), true))
        runCurrent()
        actions.engine.pause = CompletableDeferred()
        bridge.submit(UiAction.Stop); runCurrent()
        assertEquals(2, actions.engine.requests.size)
        actions.state.value = ready.copy(media = ready.media.copy(authorization = auth.copy(sessionId = "replacement", generation = 8u), target = MediaTarget(11u, 8u)))
        actions.engine.pause!!.complete(Unit)
        bridge.close(); bridge.join()
        assertEquals(0, actions.stops); assertTrue(actions.actions.none { it == UiAction.Stop })
    }
    @Test fun lateFailureCannotStopNewTarget() = runTest {
        val actions = Actions(); actions.engine.pause = CompletableDeferred()
        val send = async { actions.sender.send(UiAction.SendInput(UiInput.Key("CTRL", true), target)) }
        runCurrent(); assertEquals(1, actions.engine.requests.size)
        actions.state.value = ready.copy(media = ready.media.copy(target = MediaTarget(11u, 8u)))
        actions.engine.fail = true; actions.engine.pause!!.complete(Unit)
        assertIs<UiResult.Unavailable>(send.await())
        assertEquals(0, actions.stops); assertEquals(1, actions.engine.requests.size)
    }
    @Test fun lateTypedTextReceiptCannotClearDraftAfterTargetReplacement() = runTest {
        val actions = Actions()
        val delivery = CompletableDeferred<Unit>()
        actions.engine.pause = delivery
        val bridge = UiRemoteInputBridge(actions, "session", auth.generation, target, this, { config }) { fail(it) }
        val receipts = mutableListOf<Boolean>()
        bridge.submitText("迟到的文本") { receipts.add(it) }
        runCurrent()
        assertEquals(1, actions.engine.requests.size)
        actions.state.value = ready.copy(media = ready.media.copy(target = MediaTarget(11u, 8u)))
        delivery.complete(Unit)
        bridge.close(); bridge.join()
        assertEquals(listOf(false), receipts)
    }

    @Test fun workerCancellationRejectsBothInFlightAndQueuedDrafts() = runTest {
        val actions = Actions()
        actions.engine.pause = CompletableDeferred()
        val workerOwner = Job(coroutineContext[Job])
        val bridge = UiRemoteInputBridge(actions, "session", auth.generation, target,
            CoroutineScope(coroutineContext + workerOwner), { config }) { fail(it) }
        val receipts = mutableListOf<Pair<String, Boolean>>()
        bridge.submitText("已派送") { receipts.add("已派送" to it) }
        runCurrent()
        assertEquals(1, actions.engine.requests.size)
        bridge.submitText("未派送") { receipts.add("未派送" to it) }
        workerOwner.cancelAndJoin()
        assertEquals(mapOf("已派送" to false, "未派送" to false), receipts.toMap())
        assertEquals(2, receipts.size)
        assertEquals(1, actions.engine.requests.size)
    }
}
