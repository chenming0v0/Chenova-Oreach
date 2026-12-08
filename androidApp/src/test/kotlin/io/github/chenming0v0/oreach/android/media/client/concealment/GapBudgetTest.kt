// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import io.github.chenming0v0.oreach.android.media.client.concealment.GapTiming.Companion.MS
import org.junit.Assert.*
import org.junit.Test

class GapBudgetTest {
    @Test fun sustainedOverloadBacksOffWithoutQueuingMoreWork() {
        val budget = GapBudget()
        assertEquals(160, budget.longSide)
        budget.completed(23 * MS, 100 * MS)
        assertFalse(budget.allowed(101 * MS, false))
        assertTrue(budget.allowed(3_100 * MS, false))
        assertFalse(budget.allowed(4_000 * MS, true))
        assertTrue(budget.sampleNs >= 6 * 23 * MS)
    }
    @Test fun repeatedLowestTierOverloadStopsSpendingGpuTime() {
        val budget = GapBudget()
        repeat(3) { budget.completed(23 * MS, (it * 4_000) * MS) }
        assertTrue(budget.exhausted)
        assertFalse(budget.allowed(20_000 * MS, false))
    }
    @Test fun upgradesSlowlyAndDropsImmediatelyWhenWorkGetsExpensive() {
        val budget = GapBudget()
        repeat(23) { budget.completed(2 * MS, it * 100 * MS) }
        assertEquals(160, budget.longSide)
        budget.completed(2 * MS, 2_400 * MS)
        assertEquals(240, budget.longSide)
        budget.completed(12 * MS, 2_500 * MS)
        assertEquals(160, budget.longSide)
        repeat(23) { budget.completed(2 * MS, (2_600 + it * 100) * MS) }
        assertEquals(160, budget.longSide)
    }
}
