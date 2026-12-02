// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopInputQueueTest {
    private class Fixture(scope: TestScope, guarded: Boolean = true) {
        val target = MediaTarget(42uL, 7uL)
        val owner = StreamConfigurationOwner()
        val start = owner.begin(MediaAuthorization("route", "profile", "approved", "peer", "key", MediaRole.Client, 7uL, 999999))
        val controller = CurrentStreamConfigurationController(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String = error("队列不应执行流切换")
        }, enabled = true)
        val barrier = requireNotNull(controller.inputBarrier)
        val sent = mutableListOf<JsonObject>()
        val failures = mutableListOf<Throwable>()
        var sending: suspend (JsonObject) -> Unit = {}
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val queue = DesktopInputQueue(target.mediaId, target.generation, { raw ->
            val payload = Json.parseToJsonElement(raw).jsonObject
            sending(payload); sent += payload
        }, { failures += it }, if (guarded) barrier else null, dispatcher, dispatcher)
        init { check(owner.submitted(start.key, target)); check(owner.streaming(start.key, target)) }
        val events get() = sent.flatMap { it.getValue("events").jsonArray.map { it.jsonObject } }
        suspend fun close() { queue.drainAndRelease(); queue.close() }
    }
    private fun key(code: Int) = buildJsonObject { put("kind", "key"); put("virtual_key", code); put("action", "down") }
    private fun release() = buildJsonObject { put("kind", "release_all") }
    private fun absolute(x: Int) = buildJsonObject { put("kind", "mouse_absolute"); put("x", x) }

    @Test fun queuedInputCannotCrossPauseAndResumeAndFreshBatchSurvives() = runTest {
        val f = Fixture(this)
        try {
            repeat(40) { f.queue.enqueue(key(65)) }
            val paused = f.barrier.pause(f.target)
            f.queue.enqueue(key(66))
            f.barrier.resume(paused)
            f.queue.enqueue(key(67)); runCurrent()
            assertEquals(listOf(key(67)), f.events)
            assertTrue(f.failures.isEmpty())
            assertTrue(f.sent.all { it["media_id"] == JsonPrimitive(42) && it["generation"] == JsonPrimitive(7) })
        } finally { f.close() }
    }
    @Test fun pauseWaitsForInFlightBatchAndRejectsAlreadyQueuedInput() = runTest {
        val f = Fixture(this); val entered = CompletableDeferred<Unit>(); val finish = CompletableDeferred<Unit>()
        f.sending = { if (!entered.isCompleted) { entered.complete(Unit); finish.await() } }
        try {
            f.queue.enqueue(key(65)); runCurrent(); assertTrue(entered.isCompleted)
            f.queue.enqueue(key(66))
            val pausing = async { f.barrier.pause(f.target) }; runCurrent()
            assertFalse(pausing.isCompleted)
            finish.complete(Unit); runCurrent()
            val paused = pausing.await()
            assertEquals(listOf(key(65)), f.events)
            f.barrier.resume(paused); f.queue.enqueue(key(67)); runCurrent()
            assertEquals(listOf(key(65), key(67)), f.events)
            assertTrue(f.failures.isEmpty())
        } finally { finish.complete(Unit); f.close() }
    }
    @Test fun stopDuringPauseReleasesWithoutReopeningRetiredInput() = runTest {
        val f = Fixture(this)
        try {
            f.queue.enqueue(key(65)); runCurrent()
            val paused = f.barrier.pause(f.target)
            f.queue.enqueue(key(66)); f.queue.stopAccepting()
            f.owner.retireCurrent(f.start.key); f.barrier.resume(paused)
            f.queue.drainAndRelease(); f.queue.enqueue(key(67)); runCurrent()
            assertEquals(listOf(key(65), release()), f.events)
            assertNull(f.barrier.capture(f.target)); assertTrue(f.failures.isEmpty())
        } finally { f.queue.close() }
    }
    @Test fun retiredTargetDropsPendingInputWithoutReportingFailure() = runTest {
        val f = Fixture(this)
        try {
            f.queue.enqueue(key(65)); f.owner.retireCurrent(f.start.key)
            f.queue.drainAndRelease()
            assertEquals(listOf(release()), f.events); assertTrue(f.failures.isEmpty())
        } finally { f.queue.close() }
    }
    @Test fun queuedReleaseAllCannotCrossEpochButStopStillReleases() = runTest {
        val f = Fixture(this)
        try {
            f.queue.enqueue(release())
            val paused = f.barrier.pause(f.target)
            f.queue.enqueue(release()); f.barrier.resume(paused)
            f.queue.enqueue(key(65)); runCurrent()
            assertEquals(listOf(key(65)), f.events)
            f.queue.enqueue(release()); runCurrent()
            assertEquals(listOf(key(65), release()), f.events)
            f.barrier.pause(f.target); f.queue.drainAndRelease()
            assertEquals(listOf(key(65), release(), release()), f.events)
            assertTrue(f.failures.isEmpty())
        } finally { f.queue.close() }
    }
    @Test fun legacyQueueKeepsCoalescingBatchLimitAndFinalRelease() = runTest {
        val f = Fixture(this, guarded = false)
        try {
            f.queue.enqueue(absolute(1)); f.queue.enqueue(absolute(2))
            repeat(33) { f.queue.enqueue(key(65 + it)) }
            f.queue.stopAccepting(); f.queue.drainAndRelease()
            assertEquals(listOf(absolute(2)) + (65..97).map(::key) + release(), f.events)
            assertTrue(f.sent.all { it.getValue("events").jsonArray.size <= 32 })
            assertTrue(f.failures.isEmpty())
        } finally { f.queue.close() }
    }
    @Test fun failedSendStillReleasesOriginalTargetOnDrain() = runTest {
        val f = Fixture(this)
        f.sending = { payload -> if (payload.getValue("events").jsonArray.any { it.jsonObject["kind"] == JsonPrimitive("key") }) error("传输拒绝") }
        try {
            f.queue.enqueue(key(65)); runCurrent()
            assertEquals(1, f.failures.size)
            f.queue.drainAndRelease()
            assertEquals(listOf(release()), f.events)
        } finally { f.queue.close() }
    }
    @Test fun drainAndReleaseClosesEnqueueWithoutPriorStopCall() = runTest {
        val f = Fixture(this)
        try {
            f.queue.enqueue(key(65)); f.queue.drainAndRelease()
            f.queue.enqueue(key(66)); runCurrent(); f.queue.drainAndRelease()
            assertEquals(listOf(key(65), release()), f.events); assertTrue(f.failures.isEmpty())
        } finally { f.queue.close() }
    }
}
