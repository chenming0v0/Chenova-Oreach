// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.guide

import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GuidePlacementTest {
    @Test fun placementKeepsPrototypeSpacingAtDifferentDisplayDensities() {
        for (density in listOf(1f, 1.25f, 1.5f, 2f, 3f)) {
            val (position, side) = placeBubble(
                spot = Rect(100f * density, 100f * density, 200f * density, 140f * density),
                bubbleW = 120f * density, bubbleH = 80f * density,
                screenW = 400f * density, screenH = 600f * density,
                preferred = GuideSide.BOTTOM, density = density,
            )
            assertEquals(GuideSide.BOTTOM, side)
            assertEquals(90f * density, position.x, .001f)
            assertEquals(152f * density, position.y, .001f)
        }
    }

    @Test fun aLargeTargetPlacesBubbleInsideWithScaledBottomInset() {
        for (density in listOf(1f, 2f, 3f)) {
            val (position, side) = placeBubble(
                spot = Rect(20f * density, 30f * density, 380f * density, 400f * density),
                bubbleW = 160f * density, bubbleH = 80f * density,
                screenW = 400f * density, screenH = 600f * density,
                preferred = null, density = density,
            )
            assertEquals(GuideSide.INSIDE, side)
            assertEquals(296f * density, position.y, .001f)
        }
    }

    @Test fun anEdgeTargetKeepsTwelveDpSafeInsetAndFallsBackAbove() {
        val density = 2f
        val (position, side) = placeBubble(
            spot = Rect(0f, 550f * density, 40f * density, 590f * density),
            bubbleW = 180f * density, bubbleH = 100f * density,
            screenW = 400f * density, screenH = 600f * density,
            preferred = GuideSide.BOTTOM, density = density,
        )
        assertEquals(GuideSide.TOP, side)
        assertEquals(12f * density, position.x)
        assertEquals(438f * density, position.y)
        assertTrue(position.y >= 12f * density)
    }
}
