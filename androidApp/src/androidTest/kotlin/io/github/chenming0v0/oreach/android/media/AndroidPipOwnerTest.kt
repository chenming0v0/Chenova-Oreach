// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.domain.MediaUiState as SharedMediaState
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** 只验证窗口/所有者状态机；真实授权、Surface 和系统回调由 SystemPipUserPathTest 验收。 */
class AndroidPipOwnerTest {
    private class Window : PipWindow {
        override var supported = true
        override var usable = true
        override var inPip = false
        var accepted = true
        var calls = 0
        var finished = 0
        var size: Pair<Int, Int>? = null
        override fun contains(view: android.view.View) = true
        override fun enter(width: Int, height: Int): Boolean {
            calls++; size = width to height
            return accepted
        }
        override fun finish() { finished++ }
    }
    private class Harness : AutoCloseable {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val auth = MediaAuthorization("route", "profile", "session", "peer", "key", MediaRole.Client, 7u, Long.MAX_VALUE)
        val original = PipSession(auth, MediaTarget(10u, 7u))
        @Volatile var current: PipSession? = original
        @Volatile var authorized = true
        var releaseBarrier: CompletableDeferred<Unit>? = null
        val closed = mutableListOf<PipSession>()
        val gates = mutableListOf<Boolean>()
        val events = mutableListOf<String>()
        val window = Window()
        var surfaceAvailable = true
        val surface = object : PipSurface {
            override fun available(session: PipSession, window: PipWindow) = surfaceAvailable
            override fun releaseInput() = Unit
        }
        val owner = AndroidPipOwner(scope, surface, { current }, { authorized }, { _, blocked -> gates += blocked },
            { events += "released"; releaseBarrier?.await() }, { if (current == it) closed += it })
        var shared = SharedMediaState(authorization = auth, target = original.target, phase = MediaPhase.Streaming, firstFrame = true)
        init { main { owner.attach(window); owner.resumed(window); owner.focusChanged(window, true); update() } }
        fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
        fun update() { owner.dimensions(current, 1920, 1080); owner.update(shared) }
        fun enter() = main { requireNotNull(owner.action(shared)).invoke() }
        fun await(block: () -> Boolean) {
            val until = SystemClock.elapsedRealtime() + 5_000
            while (SystemClock.elapsedRealtime() < until) {
                var ready = false
                main { ready = block() }
                if (ready) return
                SystemClock.sleep(10)
            }
            error("等待 PiP 状态机超时")
        }
        override fun close() { scope.cancel() }
    }

    @Test fun acceptedRequestWaitsForSystemCallbackAndRestoreKeepsOwner() = Harness().use { h ->
        h.enter(); h.await { h.window.calls == 1 }
        h.main {
            assertFalse(h.owner.state.value.active)
            assertTrue(h.owner.state.value.entering)
            assertTrue(h.owner.state.value.inputBlocked)
            assertEquals(1920 to 1080, h.window.size)
            assertEquals(listOf("released"), h.events)
            h.window.inPip = true
            h.owner.paused(h.window); h.owner.focusChanged(h.window, false)
            h.owner.modeChanged(h.window, true)
            assertTrue(h.owner.state.value.active)
            assertTrue(h.closed.isEmpty())
            h.window.inPip = false
            h.owner.modeChanged(h.window, false)
            assertTrue(h.owner.state.value.inputBlocked)
            h.owner.resumed(h.window); h.owner.focusChanged(h.window, true)
            assertFalse(h.owner.state.value.inputBlocked)
            assertTrue(h.closed.isEmpty())
            assertNotNull(h.owner.action(h.shared))
        }
    }
    @Test fun rejectedSystemRequestDoesNotPublishSuccessOrStopPlayback() = Harness().use { h ->
        h.main { h.window.accepted = false }
        h.enter(); h.await { h.owner.state.value.failure != null }
        h.main {
            assertFalse(h.owner.state.value.active)
            assertFalse(h.owner.state.value.entering)
            assertFalse(h.owner.state.value.inputBlocked)
            assertTrue(h.closed.isEmpty())
            assertNotNull(h.owner.action(h.shared))
        }
    }
    @Test fun closureRechecksTargetWindowAndAuthorizationAfterInputWait() = Harness().use { h ->
        h.main { h.releaseBarrier = CompletableDeferred() }
        h.enter()
        h.main {
            h.current = h.original.copy(target = h.original.target.copy(generation = 8u))
            h.releaseBarrier!!.complete(Unit)
        }
        h.await { h.owner.state.value.failure != null }
        h.main { assertEquals(0, h.window.calls); assertTrue(h.closed.isEmpty()) }
    }
    @Test fun oldActionHostMissingFrameAndUnsupportedWindowStayUnavailable() = Harness().use { h ->
        h.main {
            val old = requireNotNull(h.owner.action(h.shared))
            h.current = h.original.copy(target = h.original.target.copy(mediaId = 11u))
            old(); assertEquals(0, h.window.calls)
            h.current = h.original
            assertNull(h.owner.action(h.shared.copy(firstFrame = false)))
            assertNull(h.owner.action(h.shared.copy(stopBusy = true)))
            assertNull(h.owner.action(h.shared.copy(authorization = h.auth.copy(role = MediaRole.Host))))
            h.surfaceAvailable = false; assertNull(h.owner.action(h.shared))
            h.surfaceAvailable = true
            h.window.supported = false; assertNull(h.owner.action(h.shared))
            h.window.supported = true; h.window.usable = false; assertNull(h.owner.action(h.shared))
            h.window.usable = true; h.owner.dimensions(h.current, null, null); assertNull(h.owner.action(h.shared))
            h.update(); h.owner.attach(Window()); old(); assertEquals(0, h.window.calls)
        }
    }
    @Test fun revokedLiveAuthorizationRejectsEvenWithPresentableSnapshot() = Harness().use { h ->
        h.authorized = false
        h.enter(); h.await { h.owner.state.value.failure != null }
        h.main { assertEquals(0, h.window.calls); assertFalse(h.owner.state.value.active) }
    }
    @Test fun dismissAfterFalseCallbackClosesOnceAndOldCallbackCannotCloseNewSession() = Harness().use { h ->
        h.enter(); h.await { h.window.calls == 1 }
        h.main {
            h.window.inPip = true; h.owner.modeChanged(h.window, true); h.owner.paused(h.window)
            h.window.inPip = false; h.owner.modeChanged(h.window, false)
            h.owner.stopped(h.window); h.owner.destroyed(h.window)
            assertEquals(listOf(h.original), h.closed)
            h.current = h.original.copy(authorization = h.auth.copy(sessionId = "new", generation = 8u), target = MediaTarget(20u, 8u))
            val next = Window()
            h.owner.attach(next); h.owner.resumed(next); h.owner.focusChanged(next, true)
            h.owner.modeChanged(h.window, false); h.owner.stopped(h.window); h.owner.destroyed(h.window)
            assertEquals(listOf(h.original), h.closed)
        }
    }
    @Test fun resumeBeforeExitCallbackAlsoRestoresWithoutClosing() = Harness().use { h ->
        h.enter(); h.await { h.window.calls == 1 }
        h.main {
            h.window.inPip = true; h.owner.modeChanged(h.window, true); h.owner.paused(h.window)
            h.owner.focusChanged(h.window, false); h.window.usable = false
            h.window.inPip = false; h.owner.resumed(h.window)
            assertTrue(h.owner.state.value.active)
            h.owner.modeChanged(h.window, false)
            h.window.usable = true; h.owner.focusChanged(h.window, true)
            assertFalse(h.owner.state.value.inputBlocked)
            assertTrue(h.closed.isEmpty())
        }
    }
    @Test fun stoppingMediaFinishesOnlyItsPipWindowAndWatchCanEnter() = Harness().use { h ->
        h.main { h.shared = h.shared.copy(viewOnly = true); h.update(); assertNotNull(h.owner.action(h.shared)) }
        h.enter(); h.await { h.window.calls == 1 }
        h.main {
            h.window.inPip = true; h.owner.modeChanged(h.window, true)
            h.current = null; h.update()
            assertEquals(1, h.window.finished)
            assertNull(h.owner.action(h.shared))
        }
    }
    @Test fun replacedSessionRejectsLateOldExitWithoutFinishingNewActivity() = Harness().use { h ->
        h.enter(); h.await { h.window.calls == 1 }
        h.main {
            h.window.inPip = true; h.owner.modeChanged(h.window, true); h.owner.paused(h.window)
            h.current = h.original.copy(authorization = h.auth.copy(sessionId = "replacement"), target = MediaTarget(30u, 7u))
            h.owner.refresh()
            h.owner.modeChanged(h.window, false); h.owner.stopped(h.window); h.owner.destroyed(h.window)
            assertTrue(h.closed.isEmpty())
            assertEquals(0, h.window.finished)
        }
    }

    @Test fun replacementBetweenStopAndDestroyCannotBecomeCleanupTarget() = Harness().use { h ->
        h.enter(); h.await { h.window.calls == 1 }
        h.main {
            h.window.inPip = true; h.owner.modeChanged(h.window, true); h.owner.paused(h.window)
            h.owner.stopped(h.window)
            h.current = h.original.copy(authorization = h.auth.copy(sessionId = "new"), target = MediaTarget(30u, 7u))
            h.owner.refresh(); h.owner.destroyed(h.window)
            assertEquals(listOf(h.original), h.closed)
            assertEquals(0, h.window.finished)
        }
    }

    @Test fun retiredLeaseCanOnlyRestoreInputAfterTheWindowReturns() = Harness().use { h ->
        h.enter(); h.await { h.window.calls == 1 }
        h.main {
            h.window.inPip = true; h.owner.modeChanged(h.window, true); h.owner.paused(h.window)
            h.owner.focusChanged(h.window, false)
            h.current = h.original.copy(authorization = h.auth.copy(sessionId = "new"), target = MediaTarget(30u, 7u))
            h.shared = h.shared.copy(authorization = h.current!!.authorization, target = h.current!!.target)
            h.update()
            assertTrue(h.owner.state.value.inputBlocked)
            h.window.inPip = false; h.owner.modeChanged(h.window, false)
            h.owner.resumed(h.window); h.owner.focusChanged(h.window, true)
            assertFalse(h.owner.state.value.inputBlocked)
            assertNotNull(h.owner.action(h.shared))
            assertTrue(h.closed.isEmpty())
        }
    }

    @Test fun destroyingCurrentActivityAlsoReleasesOwnerWithoutPip() = Harness().use { h ->
        h.main {
            h.owner.destroyed(h.window)
            assertEquals(listOf(h.original), h.closed)
            h.owner.destroyed(h.window)
            assertEquals(listOf(h.original), h.closed)
        }
    }

    @Test fun ratiosUseRemoteDimensionsWithinSystemLimits() {
        assertEquals(1920 to 1080, pipAspectRatio(1920, 1080))
        assertEquals(1080 to 1920, pipAspectRatio(1080, 1920))
        assertEquals(239 to 100, pipAspectRatio(32767, 1))
        assertEquals(100 to 239, pipAspectRatio(1, 32767))
        assertEquals(239 to 100, pipAspectRatio(239, 100))
    }
}
