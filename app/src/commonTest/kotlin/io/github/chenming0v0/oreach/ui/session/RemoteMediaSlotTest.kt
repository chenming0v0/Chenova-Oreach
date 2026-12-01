// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.ControlledComposition
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(androidx.compose.runtime.InternalComposeApi::class)
class RemoteMediaSlotTest {
    private class EmptyApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun onClear() = Unit
    }
    @Test fun slotPassesOptionsAndKeepsOwnerWhenInputIsDisabled() = runTest {
        val recomposer = Recomposer(coroutineContext)
        val composition = ControlledComposition(EmptyApplier(), recomposer)
        val options = mutableStateOf(RemoteSurfaceOptions(true, TouchMode.POINTER, false, false, false))
        var mounted = 0
        var disposed = 0
        var latest: RemoteSurfaceOptions? = null
        composition.composeContent {
            RemoteMediaSlot(options.value, Modifier) { modifier, received ->
                assertEquals(Modifier, modifier)
                latest = received
                DisposableEffect(Unit) { mounted++; onDispose { disposed++ } }
            }
        }
        composition.applyChanges()
        assertEquals(1, mounted); assertTrue(requireNotNull(latest).nativePointerEnabled)
        options.value = options.value.copy(nativePointerEnabled = false)
        composition.recordModificationsOf(setOf(options))
        composition.recompose(); composition.applyChanges()
        assertFalse(requireNotNull(latest).nativePointerEnabled)
        assertEquals(1, mounted); assertEquals(0, disposed)
        composition.dispose(); recomposer.cancel()
        assertEquals(1, disposed)
    }
}
