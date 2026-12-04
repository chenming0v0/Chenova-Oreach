// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.assets

import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import io.github.chenming0v0.oreach.ui.theme.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrototypeAssetsTest {
    @Test fun emptyGlassSaturationPreservesAlphaAndNeutralColors() {
        val matrix = prototypeEmptyGlassMatrix()
        assertEquals(1f, matrix[3, 3])
        for (row in 0..2) {
            assertEquals(1f, (0..2).sumOf { matrix[row, it].toDouble() }.toFloat(), .0001f)
            assertEquals(0f, matrix[row, 4])
            assertTrue(matrix[row, row] > 1f)
        }
    }

    @Test
    fun everyOriginalIconBuildsAtThreeStrokeWidths() {
        assertEquals(73, prototypeGlyphNames.size)
        for (name in prototypeGlyphNames) for (width in listOf(1.6f, 1.8f, 3f)) {
            val vector = prototypeGlyphVector(name, width)
            assertEquals(24f, vector.viewportWidth, name)
            assertEquals(24f, vector.viewportHeight, name)
            assertTrue(vector.root.size > 0, name)
            for (group in vector.root) {
                val path = (group as VectorGroup)[0] as VectorPath
                assertTrue(path.pathData.isNotEmpty(), name)
                assertEquals(StrokeCap.Round, path.strokeLineCap, name)
                assertEquals(StrokeJoin.Round, path.strokeLineJoin, name)
                if (path.stroke != null) assertEquals(width, path.strokeLineWidth, name)
            }
        }
    }

    private fun path(name: String, index: Int): VectorPath =
        (prototypeGlyphVector(name, 1.8f).root[index] as VectorGroup)[0] as VectorPath

    @Test
    fun mixedFillAndStrokeArePerElement() {
        for (name in listOf("sliders", "pip")) {
            assertNull(path(name, 0).fill)
            assertNotNull(path(name, 0).stroke)
            val filledIndex = if (name == "sliders") 2 else 1
            assertNotNull(path(name, filledIndex).fill)
            assertNull(path(name, filledIndex).stroke)
        }
        assertNull(path("play", 0).fill)
        assertNull(path("play", 1).fill)
        assertNotNull(path("win", 0).fill)
        assertNull(path("win", 0).stroke)
        assertEquals(3, prototypeGlyphVector("more", 1.8f).root.size)
        assertNotNull(path("more", 2).fill)
    }

    @Test
    fun serverPreservesHolesAndTransformOrder() {
        val group = prototypeGlyphVector("srv", 1.8f).root[0] as VectorGroup
        assertEquals(.3203f, group.scaleX)
        assertEquals(3.11f - 79f * .3203f, group.translationX, .00001f)
        assertEquals(3f - 52.5f * .3203f, group.translationY, .00001f)
        assertEquals(PathFillType.EvenOdd, (group[0] as VectorPath).pathFillType)
        assertNull((group[0] as VectorPath).stroke)
    }

    @Test
    fun miuixThemeUsesPrototypeTokensInBothModes() {
        for (colors in listOf(OreachDarkColors, OreachLightColors)) {
            val actual = colors.toMiuixColors()
            assertEquals(colors.bg, actual.background)
            assertEquals(colors.dialog, actual.surfaceContainer)
            assertEquals(colors.onSurface, actual.onSurface)
            assertEquals(colors.primary, actual.primary)
            assertEquals(colors.primaryDisabled, actual.disabledPrimaryButton)
            assertEquals(colors.scrim, actual.windowDimming)
        }
    }

    @Test
    fun routeFilterPreservesAlphaAndNeutralGray() {
        val clear = prototypeRouteMatrix("ts", false)
        assertEquals(1f, clear[0, 0], .00001f)
        assertEquals(0f, clear[0, 1], .00001f)
        for (source in listOf("official", "server", "ts", "none")) for (glass in listOf(false, true)) {
            val matrix = prototypeRouteMatrix(source, glass)
            assertEquals(1f, matrix[3, 3])
            for (row in 0..2) {
                assertEquals(if (source == "none") .7f else 1f, (0..2).sumOf { matrix[row, it].toDouble() }.toFloat(), .0001f)
            }
        }
    }

    @Test
    fun springReturnsToRestAfterOvershoot() {
        assertEquals(0f, OreachMotion.spring.transform(0f))
        assertEquals(1f, OreachMotion.spring.transform(1f))
        assertTrue(OreachMotion.spring.transform(10f / 26f) > 1.08f)
        assertTrue(OreachMotion.bounce.transform(8f / 26f) > 1.16f)
    }
}
