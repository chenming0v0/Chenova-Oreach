// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.view.MotionEvent

/** 仅维护触点快照，不访问 Android 运行时；由注入线程独占。 */
internal class AndroidTouchState {
    data class Contact(val id: Int, val x: Float, val y: Float, val pressure: Float)
    data class Frame(val downTime: Long, val eventTime: Long, val action: Int, val contacts: List<Contact>)

    private val contacts = linkedMapOf<Long, Contact>()
    private var downTime = 0L

    fun contains(pointer: Long): Boolean = pointer in contacts

    fun down(pointer: Long, x: Float, y: Float, pressure: Float, now: Long): Frame {
        if (pointer in contacts) return move(pointer, x, y, pressure, now)!!
        val used = contacts.values.map { it.id }.toSet()
        val id = (0..31).firstOrNull { it !in used }
            ?: throw IllegalStateException("同时按下的触点超过 Android 的 32 点上限")
        if (contacts.isEmpty()) downTime = now
        contacts[pointer] = Contact(id, x, y, pressure)
        val index = contacts.size - 1
        val action = if (index == 0) MotionEvent.ACTION_DOWN
            else MotionEvent.ACTION_POINTER_DOWN or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        return frame(action, now)
    }

    fun move(pointer: Long, x: Float, y: Float, pressure: Float, now: Long): Frame? {
        val previous = contacts[pointer] ?: return null
        contacts[pointer] = previous.copy(x = x, y = y, pressure = pressure)
        return frame(MotionEvent.ACTION_MOVE, now)
    }

    /** 越界抬指使用最后有效位置，避免黑边或旋转导致触点无法释放。 */
    fun up(pointer: Long, now: Long, x: Float? = null, y: Float? = null): Frame? {
        val previous = contacts[pointer] ?: return null
        contacts[pointer] = previous.copy(x = x ?: previous.x, y = y ?: previous.y, pressure = 0f)
        val index = contacts.keys.indexOf(pointer)
        val action = if (contacts.size == 1) MotionEvent.ACTION_UP
            else MotionEvent.ACTION_POINTER_UP or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        return frame(action, now)
    }

    /** Android ACTION_CANCEL 终止整次手势，不能只从数组里移除一个仍按下的指针。 */
    fun cancel(now: Long): Frame? {
        if (contacts.isEmpty()) return null
        return frame(MotionEvent.ACTION_CANCEL, now)
    }

    /** 只有系统接受释放后才移除状态；注入被拒绝时仍能重试 CANCEL。 */
    fun accepted(frame: Frame) {
        when (frame.action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_CANCEL -> contacts.clear()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = frame.action shr MotionEvent.ACTION_POINTER_INDEX_SHIFT
                val id = frame.contacts[index].id
                val pointer = contacts.entries.firstOrNull { it.value.id == id }?.key
                if (pointer != null) contacts.remove(pointer)
            }
        }
        if (contacts.isEmpty()) downTime = 0L
    }

    private fun frame(action: Int, now: Long) = Frame(downTime, now, action, contacts.values.toList())

    companion object {
        // 协议触点为 uint32，负值专供鼠标模拟触点，参与同一个 Android 指针 ID 分配池。
        const val MOUSE_POINTER = -1L
    }
}
