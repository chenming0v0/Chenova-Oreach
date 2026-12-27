// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.view.KeyEvent as K
import org.junit.Assert.*
import org.junit.Test

class AndroidKeyMapTest {
    @Test fun desktopKeyboardAndNavigationContractIsPreserved() {
        val expected = mapOf(0x41 to K.KEYCODE_A, 0x5a to K.KEYCODE_Z, 0x30 to K.KEYCODE_0,
            0x39 to K.KEYCODE_9, 0x70 to K.KEYCODE_F1, 0x7b to K.KEYCODE_F12,
            0x60 to K.KEYCODE_NUMPAD_0, 0x69 to K.KEYCODE_NUMPAD_9,
            0x6a to K.KEYCODE_NUMPAD_MULTIPLY, 0x6f to K.KEYCODE_NUMPAD_DIVIDE,
            0x25 to K.KEYCODE_DPAD_LEFT, 0x28 to K.KEYCODE_DPAD_DOWN,
            0x1b to K.KEYCODE_BACK, 0x5b to K.KEYCODE_HOME, 0x5c to K.KEYCODE_META_RIGHT,
            0xba to K.KEYCODE_SEMICOLON, 0xbb to K.KEYCODE_EQUALS, 0xdc to K.KEYCODE_BACKSLASH,
            0xde to K.KEYCODE_APOSTROPHE, 0xa0 to K.KEYCODE_SHIFT_LEFT, 0xa1 to K.KEYCODE_SHIFT_RIGHT,
            0xa2 to K.KEYCODE_CTRL_LEFT, 0xa3 to K.KEYCODE_CTRL_RIGHT,
            0xa4 to K.KEYCODE_ALT_LEFT, 0xa5 to K.KEYCODE_ALT_RIGHT)
        expected.forEach { (vk, code) ->
            assertEquals(code, AndroidKeyMap.keyCode(vk, 0))
            assertEquals(code, AndroidKeyMap.keyCode(vk, AndroidKeyMap.NON_NORMALIZED))
        }
        assertNull(AndroidKeyMap.keyCode(0xff, 0))
    }

    @Test fun extendedFlagDistinguishesKeypadEnterAndRightModifiers() {
        assertEquals(K.KEYCODE_ENTER, AndroidKeyMap.keyCode(0x0d, 0))
        assertEquals(K.KEYCODE_NUMPAD_ENTER, AndroidKeyMap.keyCode(0x0d, 1))
        assertEquals(K.KEYCODE_NUMPAD_ENTER, AndroidKeyMap.keyCode(0x0d, 3))
        assertEquals(K.KEYCODE_CTRL_LEFT, AndroidKeyMap.keyCode(0x11, 0))
        assertEquals(K.KEYCODE_CTRL_RIGHT, AndroidKeyMap.keyCode(0x11, 1))
        assertEquals(K.KEYCODE_ALT_RIGHT, AndroidKeyMap.keyCode(0x12, 1))
    }

    @Test fun reportedAndHeldModifiersCombineWithoutStuckSideBits() {
        val state = AndroidKeyState()
        state.key(0xa0, true, 1, 2, 100L)!!.also(state::accepted)
        state.key(0xa1, true, 1, 2, 110L)!!.also(state::accepted)
        val letter = state.key(0x41, true, 15, 2, 120L)!!
        assertEquals(K.META_SHIFT_ON or K.META_CTRL_ON or K.META_ALT_ON or K.META_META_ON or
            K.META_SHIFT_LEFT_ON or K.META_SHIFT_RIGHT_ON, letter.metaState)
        val rightUp = state.key(0xa1, false, 1, 2, 130L)!!
        assertEquals(K.META_SHIFT_ON or K.META_SHIFT_LEFT_ON, rightUp.metaState)
        state.accepted(rightUp)
        val leftUp = state.key(0xa0, false, 1, 2, 140L)!!
        assertEquals(0, leftUp.metaState)
        state.accepted(leftUp)
        assertEquals(0, state.metaState)
    }

    @Test fun repeatedDownKeepsDownTimeAndUpClearsOnlyAfterAccepted() {
        val state = AndroidKeyState()
        state.key(0x41, true, 0, 0, 100L)!!.also(state::accepted)
        val repeated = state.key(0x41, true, 0, 2, 110L)!!
        assertEquals(1, repeated.repeat)
        assertEquals(100L, repeated.downTime)
        val up = state.key(0x41, false, 0, 2, 120L)!!
        assertEquals(0, up.repeat)
        assertEquals(100L, up.downTime)
        assertEquals(listOf(K.KEYCODE_A), state.releaseAll(130L).map { it.code })
        state.accepted(up)
        assertTrue(state.releaseAll(140L).isEmpty())
    }

    @Test fun keypadEnterAndMainEnterReleaseIndependently() {
        val state = AndroidKeyState()
        state.key(0x0d, true, 0, 0, 100L)!!.also(state::accepted)
        state.key(0x0d, true, 0, 3, 110L)!!.also(state::accepted)
        state.key(0x0d, false, 0, 1, 120L)!!.also(state::accepted)
        val remaining = state.releaseAll(130L)
        assertEquals(listOf(K.KEYCODE_ENTER), remaining.map { it.code })
        assertEquals(100L, remaining.single().downTime)
    }

    @Test fun disconnectReleasesKeysBeforeModifierAndRetriesFailedReleases() {
        val state = AndroidKeyState()
        state.key(0xa2, true, 2, 0, 100L)!!.also(state::accepted)
        state.key(0x41, true, 2, 0, 110L)!!.also(state::accepted)
        val release = state.releaseAll(120L)
        assertEquals(listOf(K.KEYCODE_A, K.KEYCODE_CTRL_LEFT), release.map { it.code })
        assertTrue(release.none { it.down })
        assertEquals(K.META_CTRL_ON or K.META_CTRL_LEFT_ON, release.first().metaState)
        assertEquals(0, release.last().metaState)
        state.accepted(release.first())
        val retry = state.releaseAll(130L)
        assertEquals(listOf(K.KEYCODE_CTRL_LEFT), retry.map { it.code })
        state.accepted(retry.single())
        assertTrue(state.releaseAll(140L).isEmpty())
        assertEquals(0, state.metaState)
    }

    @Test fun unknownKeyDoesNotChangeHeldKeysAndNormalMouseNavigationHasMatchedUps() {
        val state = AndroidKeyState()
        state.key(0x41, true, 0, 0, 100L)!!.also(state::accepted)
        assertNull(state.key(0xff, true, 0, 2, 110L))
        val back = state.mouseButton(3, K.KEYCODE_BACK, true, 120L)!!
        assertTrue(back.down)
        val backUp = state.mouseButton(3, K.KEYCODE_BACK, false, 130L)!!
        assertFalse(backUp.down)
        assertEquals(120L, backUp.downTime)
        state.accepted(backUp)
        assertEquals(listOf(K.KEYCODE_A), state.releaseAll(140L).map { it.code })
    }

    @Test fun capsLockRepeatDoesNotToggleTwice() {
        val state = AndroidKeyState()
        state.key(0x14, true, 0, 0, 100L)!!.also(state::accepted)
        val repeat = state.key(0x14, true, 0, 0, 110L)!!
        assertEquals(K.META_CAPS_LOCK_ON, repeat.metaState)
        state.key(0x14, false, 0, 0, 120L)!!.also(state::accepted)
        val next = state.key(0x14, true, 0, 0, 130L)!!
        assertEquals(0, next.metaState)
    }
}
