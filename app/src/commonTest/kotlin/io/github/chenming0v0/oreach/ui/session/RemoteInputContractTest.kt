// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.ui.keymap.*
import kotlin.test.*

class RemoteInputContractTest {
    private val info = RemoteSessionInfo("测试主机", path = RemotePath("测试线路", "直连", RemoteSource.SERVER))
    private fun button(label: String, down: Boolean) = RemoteInputEvent.Button(requireNotNull(remoteButton(label)), down)

    @Test fun watchOnlyBlocksEveryInputKindButStillReleasesHeldKeys() {
        val state = RemoteSessionState(info, RemoteSessionActions(stop = {}), RemoteRuntimeState(active = true, watchOnly = false))
        val events = mutableListOf<RemoteInputEvent>()
        val input = RemoteInputController({ state.canControl }, events::add)
        input.press("hold", remoteChord("Ctrl+Shift+Esc"))
        state.update(info, state.runtime.copy(watchOnly = true), RemoteStatistics())
        input.press("blocked", remoteChord("A"))
        input.text("中文"); input.scroll(vertical = 120); input.move(0.1f, 0.2f)
        assertEquals(listOf<RemoteInputEvent>(button("Ctrl", true), button("Shift", true), button("Esc", true),
            button("Esc", false), button("Shift", false), button("Ctrl", false)), events)
    }

    @Test fun sharedModifierStaysDownUntilLastTouchReleases() {
        val events = mutableListOf<RemoteInputEvent>()
        val input = RemoteInputController({ true }, events::add)
        input.press(1, remoteChord("Ctrl+C")); input.press(2, remoteChord("Ctrl+V"))
        input.release(1)
        assertFalse(button("Ctrl", false) in events)
        input.release(2)
        assertEquals(listOf<RemoteInputEvent>(button("Ctrl", true), button("C", true), button("V", true),
            button("C", false), button("V", false), button("Ctrl", false)), events)
        input.releaseAll()
        assertEquals(6, events.size)
    }

    @Test fun cancelledChordAndMouseReleaseInReverseOrder() {
        val events = mutableListOf<RemoteInputEvent>()
        val input = RemoteInputController({ true }, events::add)
        try { input.press("pointer", remoteChord("Alt+左键")) } finally { input.release("pointer") }
        assertEquals(listOf<RemoteInputEvent>(button("Alt", true), button("左键", true), button("左键", false), button("Alt", false)), events)
    }

    @Test fun joystickChangesDirectionWithoutRepeatingHeldKey() {
        val events = mutableListOf<RemoteInputEvent>()
        val input = RemoteInputController({ true }, events::add)
        val joy = KeymapKey(1, KeymapKeyType.JOY, "WASD", x = 50f, y = 50f)
        input.press(1, keymapButtons(joy, -0.8f, -0.8f))
        input.press(1, keymapButtons(joy, 0.8f, -0.8f))
        input.press(1, keymapButtons(joy))
        assertEquals(listOf<RemoteInputEvent>(button("W", true), button("A", true), button("A", false), button("D", true),
            button("D", false), button("W", false)), events)
    }

    @Test fun editingMovesDraftWithoutSendingControl() {
        val keymap = KeymapState()
        keymap.on = true
        val events = mutableListOf<RemoteInputEvent>()
        val input = RemoteInputController({ keymap.on && !keymap.edit }, events::add)
        keymap.beginEdit()
        keymap.moveKey(1, 40f, 60f)
        input.press(1, keymapButtons(keymap.keys.first()))
        input.text("不应发送")
        assertTrue(events.isEmpty())
        keymap.cancelEdit()
        assertEquals(4.5f, keymap.keys.first().x)
        input.chord("Esc")
        assertEquals(listOf<RemoteInputEvent>(button("Esc", true), button("Esc", false)), events)
    }

    @Test fun committedTextAndWheelHaveUnambiguousUnits() {
        val events = mutableListOf<RemoteInputEvent>()
        val input = RemoteInputController({ true }, events::add)
        input.text("中文🙂"); input.scroll(vertical = -120); input.move(0.01f, -0.02f)
        assertEquals(listOf<RemoteInputEvent>(RemoteInputEvent.Text("中文🙂"), RemoteInputEvent.Scroll(0, -120),
            RemoteInputEvent.RelativePointer(0.01f, -0.02f)), events)
        assertEquals(RemoteButton.Keyboard(RemoteKey.NUMPAD_1), remoteButton("Num1"))
        assertTrue(remoteChord("Ctrl+未知键").isEmpty())
    }
}
