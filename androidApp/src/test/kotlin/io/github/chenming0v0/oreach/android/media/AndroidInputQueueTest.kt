// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.MediaTarget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AndroidInputQueueTest {
    @Test fun congestedMovesCoalesceOnlyBeforeTheNextButtonOrPermissionChange() = runBlocking {
        val queue = AndroidInputQueue()
        val first = AndroidProductionInput.Ticket(MediaTarget(7u, 1u), null, Any(), false)
        val second = first.copy(permission = Any())
        fun add(event: String, ticket: AndroidProductionInput.Ticket = first, move: Boolean = true) =
            assertTrue(queue.offer(AndroidInputQueue.Entry(event, ticket, move)))
        repeat(200) { add("移动$it") }
        add("按下", move = false)
        repeat(130) { add("拖拽$it") }
        add("抬起", move = false)
        add("恢复前")
        add("恢复后", second)
        assertEquals(listOf("移动199", "按下", "拖拽129", "抬起", "恢复前", "恢复后"), List(6) { queue.take().batch })
    }
}
