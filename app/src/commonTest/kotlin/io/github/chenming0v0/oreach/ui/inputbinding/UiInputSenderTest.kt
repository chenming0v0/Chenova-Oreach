// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.inputbinding

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class UiInputSenderTest {
    private val target = MediaTarget(10uL, 7uL)
    private fun ready() = UiSnapshot(media = MediaUiState(
        authorization = MediaAuthorization("route", "profile", "session", "peer", "public", MediaRole.Client, 7uL, Long.MAX_VALUE),
        target = target, phase = MediaPhase.Streaming, firstFrame = true,
        platform = MediaPlatformState(inputAvailable = true, inputEnabled = true),
    ))
    private class Recorder : EnginePort {
        val batches = mutableListOf<JsonObject>()
        var accept = true
        override suspend fun request(operation: String, payload: String): String {
            assertEquals("media.input", operation)
            val batch = Json.parseToJsonElement(payload).jsonObject
            batches += batch
            return """{"schema_version":1,"accepted_count":${if (accept) batch.getValue("events").jsonArray.size else 0}}"""
        }
        override fun shutdown() = Unit
    }

    @Test fun sendsChordWithCurrentTargetAndModifierBits() = runTest {
        val engine = Recorder(); val sender = UiInputSender(engine, ::ready) { fail("unexpected stop") }
        for ((key, down) in listOf("CTRL" to true, "C" to true, "C" to false, "CTRL" to false)) {
            assertIs<UiResult.Completed>(sender.send(UiAction.SendInput(UiInput.Key(key, down), target)))
        }
        assertEquals(listOf(2, 2, 2, 0), engine.batches.map { it.getValue("events").jsonArray[0].jsonObject.getValue("modifiers").jsonPrimitive.int })
        engine.batches.forEach { assertEquals("10", it.getValue("media_id").jsonPrimitive.content); assertEquals("7", it.getValue("generation").jsonPrimitive.content) }
    }

    @Test fun refusesWatchAndStaleGenerationWithoutSending() = runTest {
        val engine = Recorder()
        val sender = UiInputSender(engine, { ready().copy(mode = UiSessionMode.View) }) { fail("validation must not stop") }
        assertIs<UiResult.Unavailable>(sender.send(UiAction.SendInput(UiInput.Key("A", true), target)))
        assertIs<UiResult.Unavailable>(sender.send(UiAction.SendInput(UiInput.ReleaseAll, target.copy(generation = 8uL))))
        assertTrue(engine.batches.isEmpty())
    }

    @Test fun releasesHeldKeysAfterInputIsDisabled() = runTest {
        var state = ready(); val engine = Recorder(); val sender = UiInputSender(engine, { state }) { fail("unexpected stop") }
        sender.send(UiAction.SendInput(UiInput.Key("SHIFT", true), target))
        state = state.copy(media = state.media.copy(platform = state.media.platform.copy(inputEnabled = false)))
        assertIs<UiResult.Completed>(sender.send(UiAction.SendInput(UiInput.ReleaseAll, target)))
        assertEquals("release_all", engine.batches.last().getValue("events").jsonArray.single().jsonObject.getValue("kind").jsonPrimitive.content)
    }

    @Test fun partialAcceptanceReleasesThenStops() = runTest {
        val engine = Recorder().apply { accept = false }; var stops = 0
        val sender = UiInputSender(engine, ::ready) { stops++ }
        assertIs<UiResult.Unavailable>(sender.send(UiAction.SendInput(UiInput.Key("CTRL", true), target)))
        assertEquals(2, engine.batches.size)
        assertEquals("release_all", engine.batches.last().getValue("events").jsonArray.single().jsonObject.getValue("kind").jsonPrimitive.content)
        assertEquals(1, stops)
    }

    @Test fun unicodeTextUsesCompleteCodePointsAndBoundedBatches() = runTest {
        val text = "中文🙂".repeat(2000); val engine = Recorder(); val sender = UiInputSender(engine, ::ready) { fail("unexpected stop") }
        assertIs<UiResult.Completed>(sender.send(UiAction.SendInput(UiInput.Text(text), target)))
        val pieces = engine.batches.flatMap { batch -> batch.getValue("events").jsonArray.map { it.jsonObject.getValue("text").jsonPrimitive.content } }
        assertEquals(text, pieces.joinToString(""))
        assertTrue(pieces.all { it.encodeToByteArray(throwOnInvalidSequence = true).size <= 512 })
        assertTrue(engine.batches.all { it.getValue("events").jsonArray.size <= 32 })
        assertFails { uiTextChunks("a\u0000b") }
    }

    @Test fun standardAndNumpadEnterRemainDistinct() {
        assertEquals(0x0d to false, uiVirtualKey("ENTER"))
        assertEquals(0x0d to true, uiVirtualKey("NUMPAD_ENTER"))
        assertEquals(0x70 to false, uiVirtualKey("F1"))
        assertEquals(0x79 to false, uiVirtualKey("F10"))
        assertNull(uiVirtualKey("UNKNOWN"))
    }
}
