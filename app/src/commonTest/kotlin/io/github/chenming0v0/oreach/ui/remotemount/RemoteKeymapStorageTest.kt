// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.remotemount

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.keymap.*
import io.github.chenming0v0.oreach.ui.guide.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class RemoteKeymapStorageTest {
    private class Secrets : SecretStore {
        val values = mutableMapOf<String, String>()
        var failRead = false
        var failWrite = false
        override fun read(key: String): String? { check(!failRead); return values[key] }
        override fun write(key: String, value: String) { check(!failWrite); values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
    @Test fun persistsWholeProfileAndLoadsBeforeStateConstruction() = runTest {
        val secrets = Secrets(); val storage = SecretKeymapStorage(secrets)
        val written = KeymapProfile("中文方案", listOf(KeymapKey(900, KeymapKeyType.KEY, "Ctrl+C", x = 20f, y = 40f)),
            41, 30, 20, false, Keymap3D(mode = "right", area = "right", noTap = true))
        storage.save("phone", written)
        val key = secrets.values.keys.single()
        secrets.values[key] = secrets.values.getValue(key).replace("\"pinchZoom\":true", "\"pinchZoom\":false")
        val loaded = requireNotNull(storage.load("phone"))
        val state = KeymapState(loaded, storage, "phone")
        assertEquals(written, state.profile()); assertTrue(state.addKey(KeymapKeyType.KEY, "B").id > 900)
        assertNull(storage.load("desktop"))
    }
    @Test fun readFailureRetriesWithoutOverwritingStoredProfile() = runTest {
        val secrets = Secrets(); val storage = SecretKeymapStorage(secrets)
        storage.save("phone", KeymapProfile(name = "原方案")); val before = secrets.values.toMap()
        secrets.failRead = true
        assertFailsWith<IllegalStateException> { storage.load("phone") }
        assertEquals(before, secrets.values)
        secrets.failRead = false
        assertEquals("原方案", storage.load("phone")!!.name)
    }
    @Test fun failedWriteKeepsEditingAndCancelRestoresLoadedRecord() = runTest {
        val secrets = Secrets(); val storage = SecretKeymapStorage(secrets)
        val initial = KeymapProfile(name = "原方案"); storage.save("phone", initial)
        val state = KeymapState(requireNotNull(storage.load("phone")), storage, "phone")
        state.beginEdit(); state.alpha = 30; secrets.failWrite = true
        assertFalse(state.saveEdit()); assertTrue(state.edit)
        state.cancelEdit(); assertEquals(initial, state.profile())
        assertEquals(initial, storage.load("phone"))
    }
    @Test fun guideWriteMergesExistingPagesAndUsesRemoteKey() {
        val secrets = Secrets(); val store = SecretGuideSeenStore(secrets)
        store.write(setOf(GuideScreen.SESSION.key))
        store.write(store.read() + GuideScreen.REMOTE.key)
        assertEquals(setOf(GuideScreen.SESSION.key, GuideScreen.REMOTE.key), SecretGuideSeenStore(secrets).read())
    }
}
