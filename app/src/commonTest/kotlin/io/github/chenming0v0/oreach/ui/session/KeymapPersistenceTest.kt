// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.ui.keymap.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class KeymapPersistenceTest {
    private class Store : KeymapStorage {
        var written: KeymapProfile? = null
        var fail = false
        var barrier: CompletableDeferred<Unit>? = null
        override suspend fun load(profileId: String) = written
        override suspend fun save(profileId: String, profile: KeymapProfile) {
            barrier?.await()
            check(!fail) { "存储失败" }
            written = profile
        }
    }
    @Test fun cancelRestoresKeysAndEverySettingWithoutWriting() = runTest {
        val store = Store()
        val state = KeymapState(storage = store)
        val initial = state.profile()
        state.beginEdit()
        state.clearKeys(); state.name = "新名"; state.alpha = 30; state.scale = 50
        state.sensitivity = 20; state.pinchZoom = true; state.vibrate = false
        state.set3d { it.copy(area = "right", noTap = true) }
        state.cancelEdit()
        assertEquals(initial, state.profile())
        assertNull(store.written)
    }
    @Test fun saveAwaitsPersistenceAndCanBeLoadedByNextSession() = runTest {
        val store = Store().apply { barrier = CompletableDeferred() }
        val state = KeymapState(storage = store, profileId = "desktop")
        state.beginEdit(); state.alpha = 37; state.moveKey(1, 50f, 20f)
        val expected = state.profile()
        val job = launch { assertTrue(state.saveEdit()) }
        runCurrent()
        assertTrue(state.edit); assertTrue(state.saving); assertNull(store.written)
        store.barrier!!.complete(Unit); job.join()
        assertFalse(state.edit); assertFalse(state.saving)
        val restored = KeymapState(requireNotNull(store.load("desktop")), store, "desktop")
        assertEquals(expected, restored.profile())
        val added = restored.addKey(KeymapKeyType.KEY, "A")
        assertEquals(restored.keys.size, restored.keys.map { it.id }.distinct().size)
        assertTrue(added.id > expected.keys.maxOf { it.id })
    }
    @Test fun failureKeepsDraftAndCancelStillRestoresOriginal() = runTest {
        val store = Store().apply { fail = true }
        val state = KeymapState(storage = store)
        val initial = state.profile()
        state.beginEdit(); state.clearKeys()
        assertFalse(state.saveEdit()); assertTrue(state.edit); assertNotNull(state.saveError)
        assertTrue(state.keys.isEmpty()); assertNull(store.written)
        state.cancelEdit(); assertEquals(initial, state.profile())
    }
    @Test fun missingStorageCannotReportSaved() = runTest {
        val state = KeymapState()
        state.beginEdit()
        assertFalse(state.saveEdit()); assertTrue(state.edit)
        assertEquals("尚未接入键位存储", state.saveError)
    }
}
