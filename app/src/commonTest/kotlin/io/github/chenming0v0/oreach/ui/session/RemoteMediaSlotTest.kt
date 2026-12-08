// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RemoteMediaSlotTest {
    private class EmptyApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun onClear() = Unit
    }
    @Test fun slotPassesDisplayAndInputChangesWithoutRemounting() = runTest {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(coroutineContext + clock)
        val runner = launch(clock) { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(EmptyApplier(), recomposer)
        val remote = RemoteSessionState(
            RemoteSessionInfo("PC", path = RemotePath("LAN", "direct", RemoteSource.SERVER)),
            RemoteSessionActions(stop = {}),
            RemoteRuntimeState(active = true, watchOnly = false),
        )
        val blocked = mutableStateOf(false)
        var mounted = 0
        var disposed = 0
        var latest: RemoteSurfaceOptions? = null
        try {
            composition.setContent {
                RemoteMediaSlot(remoteSurfaceOptions(remote, focused = true, blocked = blocked.value), Modifier) { modifier, received ->
                    assertEquals(Modifier, modifier)
                    latest = received
                    DisposableEffect(Unit) { mounted++; onDispose { disposed++ } }
                }
            }
            runCurrent()
            assertEquals(1, mounted); assertTrue(requireNotNull(latest).nativePointerEnabled)
            assertFalse(requireNotNull(latest).avoidDisplayCutout)
            remote.notchAdaptive = true
            // 用正常快照通知和帧驱动重组，验证开关与画面参数使用同一份会话状态。
            Snapshot.sendApplyNotifications()
            runCurrent()
            clock.sendFrame(16_000_000L)
            runCurrent()
            assertTrue(requireNotNull(latest).avoidDisplayCutout)
            assertEquals(1, mounted); assertEquals(0, disposed)
            remote.notchAdaptive = false
            blocked.value = true
            Snapshot.sendApplyNotifications()
            runCurrent()
            clock.sendFrame(32_000_000L)
            runCurrent()
            assertFalse(requireNotNull(latest).avoidDisplayCutout)
            assertFalse(requireNotNull(latest).nativePointerEnabled)
            assertEquals(1, mounted); assertEquals(0, disposed)
        } finally {
            composition.dispose()
            recomposer.cancel()
            runner.join()
        }
        assertEquals(1, disposed)
    }
}
