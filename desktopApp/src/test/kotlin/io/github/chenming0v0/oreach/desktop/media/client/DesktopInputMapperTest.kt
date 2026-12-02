// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import io.github.chenming0v0.oreach.domain.*
import java.awt.Canvas
import java.awt.event.KeyEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import kotlin.test.*

class DesktopInputMapperTest {
    @Test fun resumedEpochAllowsHeldKeyAndDropsPausedKey() = runBlocking {
        val owner = StreamConfigurationOwner(); val target = MediaTarget(42uL, 7uL)
        val start = owner.begin(MediaAuthorization("route", "profile", "approved", "peer", "key", MediaRole.Client, 7uL, 999999))
        owner.submitted(start.key, target); owner.streaming(start.key, target)
        val controller = CurrentStreamConfigurationController(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String = error("映射器不执行流切换")
        }, enabled = true)
        val barrier = requireNotNull(controller.inputBarrier)
        val canvas = Canvas(); val sent = Channel<JsonObject>(Channel.UNLIMITED); val failures = Channel<Throwable>(Channel.UNLIMITED)
        val mapper = DesktopInputMapper(canvas, target.mediaId, target.generation, 1280, 720,
            { sent.send(Json.parseToJsonElement(it).jsonObject) }, { failures.trySend(it) }, inputBarrier = barrier)
        fun down(code: Int) = canvas.keyListeners.single().keyPressed(KeyEvent(canvas, KeyEvent.KEY_PRESSED, 0L, 0, code, KeyEvent.CHAR_UNDEFINED))
        suspend fun nextKey(): Int = withTimeout(5_000) { sent.receive().getValue("events").jsonArray.single().jsonObject.getValue("virtual_key").jsonPrimitive.int }
        mapper.attach()
        try {
            down(KeyEvent.VK_A); assertEquals(KeyEvent.VK_A, nextKey())
            val first = barrier.pause(target); barrier.resume(first)
            down(KeyEvent.VK_A); assertEquals(KeyEvent.VK_A, nextKey())
            val second = barrier.pause(target); down(KeyEvent.VK_B)
            barrier.resume(second); down(KeyEvent.VK_B)
            assertEquals(KeyEvent.VK_B, nextKey())
            mapper.stopAccepting(); mapper.drainAndRelease()
            assertEquals("release_all", withTimeout(5_000) { sent.receive().getValue("events").jsonArray.single().jsonObject.getValue("kind").jsonPrimitive.content })
            assertTrue(sent.tryReceive().isFailure); assertTrue(failures.tryReceive().isFailure)
        } finally { mapper.closeAfterStop() }
    }
    @Test fun legacyMapperPreservesUnicodeChunksAndFinalRelease() = runBlocking {
        val canvas = Canvas(); val events = Channel<JsonObject>(Channel.UNLIMITED); val failures = Channel<Throwable>(Channel.UNLIMITED)
        val mapper = DesktopInputMapper(canvas, 42uL, 7uL, 1280, 720, { raw ->
            Json.parseToJsonElement(raw).jsonObject.getValue("events").jsonArray.forEach { events.send(it.jsonObject) }
        }, { failures.trySend(it) })
        mapper.attach()
        try {
            val text = "🙂".repeat(300)
            mapper.text(text); mapper.stopAccepting(); mapper.drainAndRelease()
            val received = mutableListOf<JsonObject>()
            while (true) { received += events.tryReceive().getOrNull() ?: break }
            val chunks = received.filter { it["kind"] == JsonPrimitive("utf8_text") }.map { it.getValue("text").jsonPrimitive.content }
            assertEquals(text, chunks.joinToString("")); assertEquals(2, chunks.size)
            assertTrue(chunks.all { it.toByteArray(Charsets.UTF_8).size <= 1024 })
            assertEquals(JsonPrimitive("release_all"), received.last()["kind"])
            assertTrue(failures.tryReceive().isFailure)
        } finally { mapper.closeAfterStop() }
    }
}
