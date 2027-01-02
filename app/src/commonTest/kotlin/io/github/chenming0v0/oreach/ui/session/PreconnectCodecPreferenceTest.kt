// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.domain.StreamPreference
import io.github.chenming0v0.oreach.ui.integration.UiAction
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Covers the codec editor binding; storage migration and startup selection have separate tests. */
class PreconnectCodecPreferenceTest {
    @Test fun allFourChoicesSaveAndReopenWithoutChangingTheOtherParametersOnEitherPlatform() = runTest {
        for (desktop in listOf(false, true)) {
            val actions = PreconnectTestActions()
            val binding = PreconnectTestBinding(this, desktop, actions)
            var editor = binding.editor()
            assertNull(editor.preference.codec)
            assertNull(editor.capability)
            assertEquals(listOf(null, "av1", "hevc", "h264"), editor.codecChoices().map { it.value })
            assertTrue(editor.codecChoices().all { it.enabled })

            editor.saveFps(60); runCurrent()
            editor.saveBitrate(21); runCurrent()
            for (codec in listOf("av1", "hevc", "h264", null)) {
                val before = editor.preference
                editor.saveCodec(codec); runCurrent()
                val request = assertIs<UiAction.SaveNextStreamConfiguration>(actions.calls.last())
                assertEquals(PRECONNECT_DEVICE.trustKey, request.deviceKey)
                assertEquals(before.copy(codec = codec), request.value)
                assertNull(editor.error)

                // A fresh editor must use the saved snapshot, not the previous editor's local state.
                editor = binding.editor()
                assertEquals(before.copy(revision = before.revision + 1, codec = codec), editor.preference)
                assertEquals(codec, editor.codecChoices().single { it.value == editor.preference.codec }.value)
            }
            assertNull(actions.owner.streamConfiguration.value.attempt)
            assertNull(actions.owner.streamConfiguration.value.submittedPreference)
            assertNull(actions.owner.streamConfiguration.value.confirmed)
        }
    }

    @Test fun resettingOneDeviceRestoresAutomaticWithoutChangingAnotherDeviceOrTheDefault() = runTest {
        for (desktop in listOf(false, true)) {
            val actions = PreconnectTestActions()
            val binding = PreconnectTestBinding(this, desktop, actions)
            val otherDevice = PRECONNECT_DEVICE.copy(id = "other-peer")
            val global = binding.editor(target = null)
            global.saveCodec("av1"); runCurrent()
            val savedDefault = global.preference

            val first = binding.editor()
            first.saveCodec("hevc"); runCurrent()
            val other = binding.editor(target = otherDevice)
            other.saveCodec("h264"); runCurrent()
            other.saveFps(90); runCurrent()
            val savedOther = other.preference
            assertEquals("hevc", binding.editor().preference.codec)
            assertEquals("h264", binding.editor(target = otherDevice).preference.codec)

            first.restoreDefaults(); runCurrent()
            val reopened = binding.editor()
            assertEquals(StreamPreference(revision = 3), reopened.preference)
            assertNull(reopened.preference.codec)
            assertNull(reopened.error)
            assertEquals(savedOther, binding.editor(target = otherDevice).preference)
            assertEquals(savedDefault, binding.editor(target = null).preference)
            assertEquals("已保存，供下次连接使用", first.message)
            assertEquals(PRECONNECT_DEVICE.trustKey,
                assertIs<UiAction.SaveNextStreamConfiguration>(actions.calls.last()).deviceKey)
        }
    }
}
