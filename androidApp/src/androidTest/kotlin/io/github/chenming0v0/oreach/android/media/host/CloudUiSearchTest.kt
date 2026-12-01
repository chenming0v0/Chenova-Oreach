// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import androidx.test.uiautomator.Configurator
import org.junit.Assert.*
import org.junit.Test

/** 假时钟和布局驱动实际查找循环；不依赖真实网络、注册或媒体。 */
class CloudUiSearchTest {
    private class Driver(var position: Int = 0, val targetAt: Int = 4, val last: Int = 5) : CloudSearchDriver<String> {
        var clock = 0L
        var probeMs = 10L
        var gestureMs = CloudUiSearch.SWIPE_MS
        var enabledAt = 0L
        var valid = true
        var complete = true
        var invalidateFirstSwipe = false
        var observations = 0
        val movements = mutableListOf<Pair<Boolean, Boolean>>()
        val stages = mutableListOf<String>()
        override fun now() = clock
        override fun pause(durationMs: Long) { clock += durationMs }
        override fun observe(deadline: Long): CloudSearchObservation<String> {
            observations++
            clock += probeMs
            val present = position == targetAt
            if (present) return CloudSearchObservation(if (clock >= enabledAt) "button" else null, true)
            return CloudSearchObservation(viewport = if (valid) CloudSearchViewport(
                listOf(0, 100, 1080, 1600), listOf(listOf(0, 100, 1080, 1600)),
                listOf("page-$position"), complete, 0, false, false) else null)
        }
        override fun swipe(viewport: CloudSearchViewport, forward: Boolean, alternateLane: Boolean, deadline: Long): Boolean {
            assertTrue(clock < deadline)
            movements.add(forward to alternateLane)
            clock += gestureMs
            if (invalidateFirstSwipe) { invalidateFirstSwipe = false; return false }
            position = (position + if (forward) 1 else -1).coerceIn(0, last)
            return true
        }
        override fun record(stage: String, durationMs: Long, observation: CloudSearchObservation<String>?,
                            forward: Boolean, changed: Boolean?) { stages.add(stage) }
    }

    @Test fun consumesAnInitialHitIncludingTheExactDeadline() {
        val driver = Driver(targetAt = 0).apply { probeMs = 10_000 }
        assertEquals("button", CloudUiSearch.find(driver, 10_000, true))
        assertTrue(driver.movements.isEmpty())
        assertEquals(1, driver.observations)
    }

    @Test fun keepsSearchingForwardPastHalfTheBudgetWhileContentChanges() {
        val driver = Driver(targetAt = 3).apply { gestureMs = 2500 }
        assertEquals("button", CloudUiSearch.find(driver, 10_000, true))
        assertEquals(listOf(true, true, true), driver.movements.map { it.first })
        assertTrue(driver.clock <= 10_000)
    }

    @Test fun findsATargetAboveTheStartingViewportAfterConfirmingTheEnd() {
        val driver = Driver(position = 2, targetAt = 1, last = 3)
        assertEquals("button", CloudUiSearch.find(driver, 10_000, true))
        assertTrue(driver.stages.contains("reverse_after_no_progress"))
        assertTrue(driver.movements.any { it.second })
        assertTrue(driver.clock <= 10_000)
    }

    @Test fun waitsForEnabledTargetWithoutScrollingItAway() {
        val driver = Driver(targetAt = 0).apply { enabledAt = 400 }
        assertEquals("button", CloudUiSearch.find(driver, 10_000, true))
        assertTrue(driver.movements.isEmpty())
        assertTrue(driver.observations > 1)
    }

    @Test fun disabledTargetCannotPass() {
        val driver = Driver(targetAt = 0).apply { enabledAt = Long.MAX_VALUE }
        assertNull(CloudUiSearch.find(driver, 1000, true))
        assertTrue(driver.movements.isEmpty())
        assertEquals("deadline", driver.stages.last())
    }

    @Test fun stationaryPageTriesBothLanesThenBothDirectionsAndStops() {
        val driver = Driver(targetAt = 1, last = 0)
        assertNull(CloudUiSearch.find(driver, 10_000, true))
        assertEquals(listOf(true to false, true to true, false to false, false to true), driver.movements)
        assertEquals("exhausted", driver.stages.last())
        assertTrue(driver.clock < 10_000)
    }

    @Test fun invalidOrIncompleteContainerCannotProduceGestures() {
        for (incomplete in listOf(false, true)) {
            val driver = Driver().apply { valid = incomplete; complete = !incomplete }
            assertNull(CloudUiSearch.find(driver, 1000, true))
            assertTrue(driver.movements.isEmpty())
            assertTrue(driver.clock <= 1010)
        }
    }

    @Test fun reacquiresAStaleContainerBeforeContinuing() {
        val driver = Driver(targetAt = 1).apply { invalidateFirstSwipe = true }
        assertEquals("button", CloudUiSearch.find(driver, 10_000, true))
        assertTrue(driver.stages.contains("container_invalid"))
        assertEquals(2, driver.movements.size)
    }

    @Test fun smallRemainingBudgetDoesNotStartAGesture() {
        val driver = Driver()
        assertNull(CloudUiSearch.find(driver, 200, true))
        assertTrue(driver.movements.isEmpty())
        assertEquals(200L, driver.clock)
    }

    @Test fun aLateProbeIsRejectedAndNeverStartsAnotherCall() {
        val driver = Driver(targetAt = 0).apply { probeMs = 10_001 }
        assertNull(CloudUiSearch.find(driver, 10_000, true))
        assertEquals(1, driver.observations)
        assertTrue(driver.movements.isEmpty())
        assertEquals("deadline", driver.stages.last())
    }

    @Test fun idleConfigurationIsRestoredOnSuccessAndFailure() {
        val config = Configurator.getInstance()
        val original = config.waitForIdleTimeout
        CloudUiScroll.withoutIdleWait { assertEquals(0L, config.waitForIdleTimeout) }
        assertEquals(original, config.waitForIdleTimeout)
        val error = runCatching { CloudUiScroll.withoutIdleWait { error("fixture") } }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(original, config.waitForIdleTimeout)
    }

    @Test fun zeroBudgetAndDialogSearchNeverScroll() {
        val zero = Driver()
        assertNull(CloudUiSearch.find(zero, 0, true))
        assertEquals(0, zero.observations)
        val dialog = Driver()
        assertNull(CloudUiSearch.find(dialog, 1000, false))
        assertTrue(dialog.movements.isEmpty())
    }
}
