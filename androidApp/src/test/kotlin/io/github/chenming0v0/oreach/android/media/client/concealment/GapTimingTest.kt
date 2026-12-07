// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import io.github.chenming0v0.oreach.android.media.client.concealment.GapTiming.Companion.MS
import org.junit.Assert.assertEquals
import org.junit.Test

class GapTimingTest {
    @Test fun movesAtRemoteSpeedOnlyAfterAMissedDeadline() {
        val time = GapTiming(60)
        val pair = time.pairNs(10_000, 50_000, 65 * MS)
        assertEquals(40 * MS, pair)
        assertEquals(0f, time.lead(16 * MS, 16 * MS, pair), 0f)
        assertEquals(1f, time.lead(40 * MS, 40 * MS, pair), 0f)
        assertEquals(0f, time.lead(40 * MS, 2 * MS, pair), 0f)
        assertEquals(0f, time.lead(81 * MS, 81 * MS, pair), 0f)
    }

    @Test fun rejectsDiscontinuitiesAndStopsAfterOneHundredMs() {
        val time = GapTiming(30)
        assertEquals(0L, time.pairNs(80_000, 80_000, 50 * MS))
        assertEquals(0L, time.pairNs(80_000, 40_000, 50 * MS))
        assertEquals(0L, time.pairNs(80_000, 160_000, 350 * MS))
        assertEquals(0f, time.lead(30 * MS, 30 * MS, 80 * MS), 0f)
        assertEquals(0.75f, time.lead(60 * MS, 60 * MS, 80 * MS), 0f)
        assertEquals(0f, time.lead(101 * MS, 101 * MS, 80 * MS), 0f)
    }
}
