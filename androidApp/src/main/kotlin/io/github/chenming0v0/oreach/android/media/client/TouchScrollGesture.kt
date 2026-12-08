// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import kotlin.math.abs
import kotlin.math.roundToInt

/** 双指启动滚动，确认滚动后允许留一指续滑或更换第二指。 */
internal class TouchScrollGesture {
    data class Contact(val id: Int, val x: Float, val y: Float)

    private var ids = emptyList<Int>()
    private var lastX = 0f
    private var lastY = 0f
    private var distance = 0f
    val active get() = ids.isNotEmpty()
    var scrolling = false
        private set

    fun reset() { ids = emptyList(); distance = 0f; scrolling = false }

    fun begin(contacts: List<Contact>) {
        reset()
        rebase(contacts)
    }

    /** 保留原触点的身份；触点数量变化只重设起点，不产生滚轮位移。 */
    fun rebase(contacts: List<Contact>) {
        val retained = ids.mapNotNull { id -> contacts.find { it.id == id } }
        val selected = (retained + contacts.filter { it.id !in ids }).take(2)
        ids = selected.map { it.id }
        if (selected.isEmpty()) { reset(); return }
        lastX = selected.map { it.x }.average().toFloat()
        lastY = selected.map { it.y }.average().toFloat()
    }

    fun move(contacts: List<Contact>): Int {
        val selected = ids.mapNotNull { id -> contacts.find { it.id == id } }
        if (selected.size != ids.size || selected.isEmpty()) return 0
        val x = selected.map { it.x }.average().toFloat()
        val y = selected.map { it.y }.average().toFloat()
        distance += abs(x - lastX) + abs(y - lastY)
        val dy = y - lastY
        lastX = x; lastY = y
        // 沿用原有滚动阈值和速度，与 Moonlight 的相对触控模式一致。
        if (distance >= 25f) scrolling = true
        return if (scrolling) (dy * 5f).roundToInt().coerceIn(-32768, 32767) else 0
    }
}
