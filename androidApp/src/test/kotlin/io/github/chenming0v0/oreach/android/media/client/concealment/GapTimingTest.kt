// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import io.github.chenming0v0.oreach.android.media.client.concealment.GapTiming.Companion.MS
import org.junit.Assert.*
import org.junit.Test

class GapTimingTest {
    @Test fun usesRemoteTimeAndStopsAtDeadline() {
        val timing = GapTiming(60)
        val span = timing.pairNs(10_000, 50_000, 65 * MS)
        assertEquals(40 * MS, span)
        assertEquals(0f, timing.lead(16 * MS, span), 0f)
        assertTrue(timing.lead(25 * MS, span) > 0f)
        assertEquals(0f, timing.lead(timing.windowNs(span), span), 0f)
        assertEquals(0L, timing.pairNs(50_000, 10_000, 40 * MS))
        assertEquals(0L, timing.pairNs(10_000, 10_000, 40 * MS))
        assertEquals(0L, timing.pairNs(10_000, 50_000, 300 * MS))
    }
    @Test fun coastsForwardWithoutOvershootingOrReversing() {
        for (fps in listOf(30, 60, 90, 120, 144)) {
            val timing = GapTiming(fps)
            val span = 80 * MS
            var previous = 0f
            for (age in timing.lateNs until timing.windowNs(span) step MS) {
                val lead = timing.lead(age, span)
                assertTrue("$fps fps 在截止前倒退", lead >= previous)
                assertTrue(lead <= age.toFloat() / span)
                assertTrue(lead <= 1.5f)
                previous = lead
            }
        }
    }
}
