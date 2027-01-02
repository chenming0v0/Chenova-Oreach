// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.view.KeyEvent as K

internal object AndroidKeyMap {
    const val EXTENDED = 1
    const val NON_NORMALIZED = 2

    /** 两种协议标志均接收 VK；非标准化标志不应再触发一次美式扫描码转换。 */
    fun keyCode(vk: Int, flags: Int): Int? {
        val extended = flags and EXTENDED != 0
        return when (vk) {
            in 0x41..0x5a -> K.KEYCODE_A + vk - 0x41
            in 0x30..0x39 -> K.KEYCODE_0 + vk - 0x30
            in 0x60..0x69 -> K.KEYCODE_NUMPAD_0 + vk - 0x60
            in 0x70..0x7b -> K.KEYCODE_F1 + vk - 0x70
            0x08 -> K.KEYCODE_DEL
            0x09 -> K.KEYCODE_TAB
            0x0c -> K.KEYCODE_CLEAR
            0x0d -> if (extended) K.KEYCODE_NUMPAD_ENTER else K.KEYCODE_ENTER
            0x10 -> K.KEYCODE_SHIFT_LEFT
            0x11 -> if (extended) K.KEYCODE_CTRL_RIGHT else K.KEYCODE_CTRL_LEFT
            0x12 -> if (extended) K.KEYCODE_ALT_RIGHT else K.KEYCODE_ALT_LEFT
            0x13 -> K.KEYCODE_BREAK
            0x14 -> K.KEYCODE_CAPS_LOCK
            0x1b -> K.KEYCODE_BACK
            0x20 -> K.KEYCODE_SPACE
            0x21 -> K.KEYCODE_PAGE_UP
            0x22 -> K.KEYCODE_PAGE_DOWN
            0x23 -> K.KEYCODE_MOVE_END
            0x24 -> K.KEYCODE_MOVE_HOME
            0x25 -> K.KEYCODE_DPAD_LEFT
            0x26 -> K.KEYCODE_DPAD_UP
            0x27 -> K.KEYCODE_DPAD_RIGHT
            0x28 -> K.KEYCODE_DPAD_DOWN
            0x2c -> K.KEYCODE_SYSRQ
            0x2d -> K.KEYCODE_INSERT
            0x2e -> K.KEYCODE_FORWARD_DEL
            // 与现有工具栏合同一致，左 Win 保留为系统主页。
            0x5b -> K.KEYCODE_HOME
            0x5c -> K.KEYCODE_META_RIGHT
            0x5d -> K.KEYCODE_MENU
            0x6a -> K.KEYCODE_NUMPAD_MULTIPLY
            0x6b -> K.KEYCODE_NUMPAD_ADD
            0x6c -> K.KEYCODE_NUMPAD_COMMA
            0x6d -> K.KEYCODE_NUMPAD_SUBTRACT
            0x6e -> K.KEYCODE_NUMPAD_DOT
            0x6f -> K.KEYCODE_NUMPAD_DIVIDE
            0x90 -> K.KEYCODE_NUM_LOCK
            0x91 -> K.KEYCODE_SCROLL_LOCK
            0xa0 -> K.KEYCODE_SHIFT_LEFT
            0xa1 -> K.KEYCODE_SHIFT_RIGHT
            0xa2 -> K.KEYCODE_CTRL_LEFT
            0xa3 -> K.KEYCODE_CTRL_RIGHT
            0xa4 -> K.KEYCODE_ALT_LEFT
            0xa5 -> K.KEYCODE_ALT_RIGHT
            0xa6 -> K.KEYCODE_BACK
            0xa7 -> K.KEYCODE_FORWARD
            0xad -> K.KEYCODE_VOLUME_MUTE
            0xae -> K.KEYCODE_VOLUME_DOWN
            0xaf -> K.KEYCODE_VOLUME_UP
            0xb0 -> K.KEYCODE_MEDIA_NEXT
            0xb1 -> K.KEYCODE_MEDIA_PREVIOUS
            0xb2 -> K.KEYCODE_MEDIA_STOP
            0xb3 -> K.KEYCODE_MEDIA_PLAY_PAUSE
            0xba -> K.KEYCODE_SEMICOLON
            0xbb -> K.KEYCODE_EQUALS
            0xbc -> K.KEYCODE_COMMA
            0xbd -> K.KEYCODE_MINUS
            0xbe -> K.KEYCODE_PERIOD
            0xbf -> K.KEYCODE_SLASH
            0xc0 -> K.KEYCODE_GRAVE
            0xdb -> K.KEYCODE_LEFT_BRACKET
            0xdc, 0xe2 -> K.KEYCODE_BACKSLASH
            0xdd -> K.KEYCODE_RIGHT_BRACKET
            0xde -> K.KEYCODE_APOSTROPHE
            else -> null
        }
    }

    fun metaState(modifiers: Int): Int =
        (if (modifiers and 1 != 0) K.META_SHIFT_ON else 0) or
            (if (modifiers and 2 != 0) K.META_CTRL_ON else 0) or
            (if (modifiers and 4 != 0) K.META_ALT_ON else 0) or
            (if (modifiers and 8 != 0) K.META_META_ON else 0)

    fun modifier(code: Int): Int = when (code) {
        K.KEYCODE_SHIFT_LEFT, K.KEYCODE_SHIFT_RIGHT -> K.META_SHIFT_ON
        K.KEYCODE_CTRL_LEFT, K.KEYCODE_CTRL_RIGHT -> K.META_CTRL_ON
        K.KEYCODE_ALT_LEFT, K.KEYCODE_ALT_RIGHT -> K.META_ALT_ON
        K.KEYCODE_META_LEFT, K.KEYCODE_META_RIGHT -> K.META_META_ON
        else -> 0
    }

    fun sideModifier(code: Int): Int = when (code) {
        K.KEYCODE_SHIFT_LEFT -> K.META_SHIFT_LEFT_ON
        K.KEYCODE_SHIFT_RIGHT -> K.META_SHIFT_RIGHT_ON
        K.KEYCODE_CTRL_LEFT -> K.META_CTRL_LEFT_ON
        K.KEYCODE_CTRL_RIGHT -> K.META_CTRL_RIGHT_ON
        K.KEYCODE_ALT_LEFT -> K.META_ALT_LEFT_ON
        K.KEYCODE_ALT_RIGHT -> K.META_ALT_RIGHT_ON
        K.KEYCODE_META_LEFT -> K.META_META_LEFT_ON
        K.KEYCODE_META_RIGHT -> K.META_META_RIGHT_ON
        else -> 0
    }
}

/** 纯状态：保存每个来源的按下时间、重复次数及修饰位，便于断连统一抬键。 */
internal class AndroidKeyState {
    data class Frame(val source: Long, val code: Int, val down: Boolean, val downTime: Long, val eventTime: Long,
                     val repeat: Int, val metaState: Int)
    private data class Held(val code: Int, val downTime: Long, var repeat: Int = 0)
    private val held = linkedMapOf<Long, Held>()
    private var reportedMeta = 0
    private var lockMeta = 0
    private var winHeld = false
    private var winUsedForCombo = false
    private var winDownTime = 0L

    val metaState: Int get() = metaFor(held.values)

    private fun metaFor(values: Collection<Held>): Int = values.fold(reportedMeta or lockMeta) { meta, key ->
        meta or AndroidKeyMap.modifier(key.code) or AndroidKeyMap.sideModifier(key.code)
    }

    fun key(vk: Int, down: Boolean, modifiers: Int, flags: Int, now: Long): Frame? =
        keyFrames(vk, down, modifiers, flags, now).lastOrNull()

    fun keyFrames(vk: Int, down: Boolean, modifiers: Int, flags: Int, now: Long): List<Frame> {
        val source = vk.toLong() or ((flags and AndroidKeyMap.EXTENDED).toLong() shl 32)
        if (vk == 0x5b) {
            if (down) {
                winHeld = true
                winUsedForCombo = false
                winDownTime = now
                return emptyList()
            } else {
                val fireHome = winHeld && !winUsedForCombo
                val downTime = winDownTime
                winHeld = false
                winUsedForCombo = false
                winDownTime = 0L
                if (!fireHome) return emptyList()
                val meta = metaState
                return listOf(
                    Frame(source, K.KEYCODE_HOME, true, downTime, now, 0, meta),
                    Frame(source, K.KEYCODE_HOME, false, downTime, now, 0, meta),
                )
            }
        }
        val code = if (vk == 0x09 && (winHeld || (modifiers and 8) != 0)) {
            if (down) winUsedForCombo = true
            K.KEYCODE_APP_SWITCH
        } else {
            AndroidKeyMap.keyCode(vk, flags) ?: return emptyList()
        }
        return listOfNotNull(transition(source, code, down, modifiers, now))
    }

    fun mouseButton(button: Int, code: Int, down: Boolean, now: Long): Frame? =
        transition(-button.toLong(), code, down, null, now)

    private fun transition(source: Long, code: Int, down: Boolean, modifiers: Int?, now: Long): Frame? {
        val previous = held[source]
        if (!down && previous == null) return null
        if (modifiers != null) reportedMeta = AndroidKeyMap.metaState(modifiers)
        val current = if (down) {
            previous?.apply { repeat++ } ?: Held(code, now).also {
                held[source] = it
                lockMeta = lockMeta xor when (code) {
                    K.KEYCODE_CAPS_LOCK -> K.META_CAPS_LOCK_ON
                    K.KEYCODE_NUM_LOCK -> K.META_NUM_LOCK_ON
                    K.KEYCODE_SCROLL_LOCK -> K.META_SCROLL_LOCK_ON
                    else -> 0
                }
            }
        } else previous!!
        val active = if (down) held.values else held.filterKeys { it != source }.values
        val modifier = AndroidKeyMap.modifier(code)
        if (!down && active.none { AndroidKeyMap.modifier(it.code) == modifier }) {
            reportedMeta = reportedMeta and modifier.inv()
        }
        return Frame(source, current.code, down, current.downTime, now, if (down) current.repeat else 0, metaFor(active))
    }

    /** 释放失败时保留按键，下一次断连清理仍可重试对应 UP。 */
    fun accepted(frame: Frame) {
        if (!frame.down) held.remove(frame.source)
    }

    fun releaseAll(now: Long): List<Frame> {
        reportedMeta = 0
        winHeld = false
        winUsedForCombo = false
        winDownTime = 0L
        val remaining = held.toMutableMap()
        return held.keys.toList().asReversed().map { source ->
            val key = remaining.remove(source)!!
            Frame(source, key.code, false, key.downTime, now, 0, metaFor(remaining.values))
        }
    }
}
