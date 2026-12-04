// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CurrentStreamInputBarrierTest {
    @Test fun legacyPlaybackAndLateStatusKeepSubmittedInputIdentity() = runTest {
        val f = CurrentStreamControllerFixture(); val owner = StreamConfigurationOwner()
        val barrier = CurrentStreamInputBarrier(owner); val start = owner.begin(f.authorization)
        assertNull(barrier.capture(f.target))
        assertTrue(owner.submitted(start.key, f.target))
        val submitted = requireNotNull(barrier.capture(f.target))
        assertTrue(owner.streaming(start.key, f.target))
        assertEquals(submitted, barrier.capture(f.target))
        var sent = 0
        assertTrue(barrier.send(submitted) { sent++ })
        assertNull(owner.streamConfiguration.value.currentStream)
        assertTrue(owner.attachCurrent(start.key, f.target, 1uL))
        assertEquals(submitted, barrier.capture(f.target))
        assertTrue(barrier.send(submitted) { sent++ }); assertEquals(2, sent)
        owner.retireCurrent(start.key)
        assertNull(barrier.capture(f.target))
        assertFalse(barrier.send(submitted) { fail("停止后不能复用初次输入") })
    }

    @Test fun lateStatusCannotReopenPausedInput() = runTest {
        val f = CurrentStreamControllerFixture(); val owner = StreamConfigurationOwner()
        val barrier = CurrentStreamInputBarrier(owner); val start = owner.begin(f.authorization)
        assertTrue(owner.submitted(start.key, f.target)); assertTrue(owner.streaming(start.key, f.target))
        val old = requireNotNull(barrier.capture(f.target)); val paused = barrier.pause(f.target)
        assertTrue(owner.attachCurrent(start.key, f.target, 1uL))
        assertNull(barrier.capture(f.target))
        assertFalse(barrier.send(old) { fail("晚到的状态不能恢复旧输入") })
        barrier.resume(paused)
        assertNotEquals(old, barrier.capture(f.target))
        assertTrue(barrier.send(requireNotNull(barrier.capture(f.target))) {})
    }

    @Test fun pauseWaitsForInFlightSendThenInvalidatesQueuedTokens() = runTest {
        val f = CurrentStreamControllerFixture(); val barrier = CurrentStreamInputBarrier(f.owner)
        val token = requireNotNull(barrier.capture(f.target)); val finish = CompletableDeferred<Unit>()
        val sending = async { barrier.send(token) { finish.await() } }; runCurrent()
        val pausing = async { barrier.pause(f.target) }; runCurrent(); assertFalse(pausing.isCompleted)
        finish.complete(Unit); assertTrue(sending.await()); val paused = pausing.await()
        assertNull(barrier.capture(f.target)); assertFalse(barrier.send(token) { fail("旧输入不得发送") })
        barrier.resume(paused); val fresh = requireNotNull(barrier.capture(f.target))
        assertNotEquals(token, fresh); assertTrue(barrier.send(fresh) {})
    }

    @Test fun oldResumeCannotOpenSecondPauseOrRevokedOwner() = runTest {
        val f = CurrentStreamControllerFixture(); val barrier = CurrentStreamInputBarrier(f.owner)
        val first = barrier.pause(f.target); barrier.resume(first)
        val second = barrier.pause(f.target); barrier.resume(first)
        assertNull(barrier.capture(f.target))
        f.owner.retireCurrent(f.start.key); barrier.resume(second)
        assertNull(barrier.capture(f.target)); assertFalse(barrier.send(first) { fail("停止后不能发送") })
    }

    @Test fun closedAndReplacementSessionNeverReuseOldEpoch() = runTest {
        val f = CurrentStreamControllerFixture(); val barrier = CurrentStreamInputBarrier(f.owner)
        val old = requireNotNull(barrier.capture(f.target)); val paused = barrier.pause(f.target)
        f.owner.closed(f.start.key)
        val auth = f.authorization.copy(sessionId = "new", generation = 2uL)
        val start = f.owner.begin(auth); val target = MediaTarget(99uL, 2uL)
        f.owner.submitted(start.key, target); f.owner.streaming(start.key, target); f.owner.attachCurrent(start.key, target, 1uL)
        barrier.resume(paused); assertNotNull(barrier.capture(target)); assertNull(barrier.capture(f.target))
        assertFalse(barrier.send(old) { fail("旧目标不得发送") })
    }

    @Test fun controllerReleaseAndChangeWaitUntilExistingInputReturns() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        val barrier = requireNotNull(controller.inputBarrier); val finish = CompletableDeferred<Unit>()
        val sending = launch { barrier.send(requireNotNull(barrier.capture(f.target))) { finish.await() } }; runCurrent()
        val changing = async { controller.changeCurrent(f.target, f.selected) }; runCurrent()
        assertEquals(listOf("media.stream.status"), f.operations())
        finish.complete(Unit); sending.join(); assertIs<StreamChangeResult.Current>(changing.await())
        assertEquals(listOf("media.stream.status", "media.input", "media.stream.change"), f.operations())
    }

    @Test fun cancellationWaitingForInputDoesNotReleaseOrStopUnchangedStream() = runTest {
        val f = CurrentStreamControllerFixture(); val controller = f.controller()
        val barrier = requireNotNull(controller.inputBarrier); val token = requireNotNull(barrier.capture(f.target))
        val finish = CompletableDeferred<Unit>()
        val sending = launch { barrier.send(token) { finish.await() } }; runCurrent()
        val changing = launch { controller.changeCurrent(f.target, f.selected) }; runCurrent(); changing.cancelAndJoin()
        assertEquals(listOf("media.stream.status"), f.operations()); assertEquals(token, barrier.capture(f.target))
        assertFalse(requireNotNull(f.state.currentChange).pending); assertFalse(f.state.currentStreamRetired)
        finish.complete(Unit); sending.join()
    }
}
