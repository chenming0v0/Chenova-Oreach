// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import kotlinx.coroutines.channels.Channel

/** 只合并同一代次内相邻的虚拟光标位置。按下、抬起和释放都是顺序边界。 */
internal class AndroidInputQueue {
    data class Entry(val batch: String, val ticket: AndroidProductionInput.Ticket, val positionOnly: Boolean)
    private val pending = ArrayDeque<Entry>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun offer(entry: Entry): Boolean {
        synchronized(pending) {
            val last = pending.lastOrNull()
            if (entry.positionOnly && last?.positionOnly == true && last.ticket == entry.ticket) pending.removeLast()
            if (pending.size >= 64) return false
            pending.addLast(entry)
        }
        wake.trySend(Unit)
        return true
    }

    suspend fun take(): Entry {
        while (true) {
            synchronized(pending) { pending.removeFirstOrNull()?.let { return it } }
            wake.receive()
        }
    }
}
