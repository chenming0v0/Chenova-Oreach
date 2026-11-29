// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.view.KeyEvent as K

internal object ClientKeyMap {
    fun virtualKey(key: Int): Int? = when (key) {
        in K.KEYCODE_A..K.KEYCODE_Z -> 0x41 + key - K.KEYCODE_A
        in K.KEYCODE_0..K.KEYCODE_9 -> 0x30 + key - K.KEYCODE_0
        in K.KEYCODE_F1..K.KEYCODE_F12 -> 0x70 + key - K.KEYCODE_F1
        in K.KEYCODE_NUMPAD_0..K.KEYCODE_NUMPAD_9 -> 0x60 + key - K.KEYCODE_NUMPAD_0
        K.KEYCODE_ENTER, K.KEYCODE_NUMPAD_ENTER -> 0x0d
        K.KEYCODE_DEL -> 0x08
        K.KEYCODE_FORWARD_DEL -> 0x2e
        K.KEYCODE_TAB -> 0x09
        K.KEYCODE_ESCAPE, K.KEYCODE_BACK -> 0x1b
        K.KEYCODE_SPACE -> 0x20
        K.KEYCODE_DPAD_LEFT -> 0x25
        K.KEYCODE_DPAD_UP -> 0x26
        K.KEYCODE_DPAD_RIGHT -> 0x27
        K.KEYCODE_DPAD_DOWN -> 0x28
        K.KEYCODE_PAGE_UP -> 0x21
        K.KEYCODE_PAGE_DOWN -> 0x22
        K.KEYCODE_MOVE_HOME -> 0x24
        K.KEYCODE_MOVE_END -> 0x23
        K.KEYCODE_INSERT -> 0x2d
        K.KEYCODE_SHIFT_LEFT -> 0xa0
        K.KEYCODE_SHIFT_RIGHT -> 0xa1
        K.KEYCODE_CTRL_LEFT -> 0xa2
        K.KEYCODE_CTRL_RIGHT -> 0xa3
        K.KEYCODE_ALT_LEFT -> 0xa4
        K.KEYCODE_ALT_RIGHT -> 0xa5
        K.KEYCODE_META_LEFT, K.KEYCODE_HOME -> 0x5b
        K.KEYCODE_META_RIGHT -> 0x5c
        K.KEYCODE_CAPS_LOCK -> 0x14
        K.KEYCODE_NUM_LOCK -> 0x90
        K.KEYCODE_SCROLL_LOCK -> 0x91
        K.KEYCODE_SYSRQ -> 0x2c
        K.KEYCODE_BREAK -> 0x13
        K.KEYCODE_NUMPAD_MULTIPLY -> 0x6a
        K.KEYCODE_NUMPAD_ADD -> 0x6b
        K.KEYCODE_NUMPAD_SUBTRACT -> 0x6d
        K.KEYCODE_NUMPAD_DOT -> 0x6e
        K.KEYCODE_NUMPAD_DIVIDE -> 0x6f
        K.KEYCODE_SEMICOLON -> 0xba
        K.KEYCODE_EQUALS -> 0xbb
        K.KEYCODE_COMMA -> 0xbc
        K.KEYCODE_MINUS -> 0xbd
        K.KEYCODE_PERIOD -> 0xbe
        K.KEYCODE_SLASH -> 0xbf
        K.KEYCODE_GRAVE -> 0xc0
        K.KEYCODE_LEFT_BRACKET -> 0xdb
        K.KEYCODE_BACKSLASH -> 0xdc
        K.KEYCODE_RIGHT_BRACKET -> 0xdd
        K.KEYCODE_APOSTROPHE -> 0xde
        else -> null
    }
    fun extended(key: Int) = key in setOf(K.KEYCODE_CTRL_RIGHT, K.KEYCODE_ALT_RIGHT, K.KEYCODE_META_LEFT,
        K.KEYCODE_META_RIGHT, K.KEYCODE_DPAD_LEFT, K.KEYCODE_DPAD_UP, K.KEYCODE_DPAD_RIGHT, K.KEYCODE_DPAD_DOWN,
        K.KEYCODE_MOVE_HOME, K.KEYCODE_MOVE_END, K.KEYCODE_PAGE_UP, K.KEYCODE_PAGE_DOWN, K.KEYCODE_INSERT,
        K.KEYCODE_FORWARD_DEL, K.KEYCODE_NUMPAD_ENTER, K.KEYCODE_NUMPAD_DIVIDE)
}
