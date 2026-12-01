// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import org.junit.Assert.*
import org.junit.Test

class DisplayInputGeometryTest {
    private fun geometry(width: Int, height: Int, videoWidth: Int = 1280, videoHeight: Int = 720) =
        CaptureGeometry(videoWidth, videoHeight, width, height, width, height, 0, 1)

    @Test fun mapsLandscapeAndPortraitContentAndRejectsLetterbox() {
        val landscape = DisplayInputGeometry.mapVideoPoint(0.5, 0.5, geometry(1920, 1080))
        assertNotNull(landscape)
        assertEquals(959.25f, landscape!!.x, 1f); assertEquals(539.25f, landscape.y, 1f)
        val portrait = DisplayInputGeometry.mapVideoPoint(0.5, 0.5, geometry(1080, 2400))
        assertNotNull(portrait)
        assertEquals(538.33f, portrait!!.x, 1.5f); assertEquals(1198.33f, portrait.y, 1.5f)
        assertNull(DisplayInputGeometry.mapVideoPoint(0.1, 0.5, geometry(1080, 2400)))
        assertNull(DisplayInputGeometry.mapVideoPoint(Double.NaN, 0.5, geometry(1920, 1080)))
    }
    @Test fun apiVersionRulesRequireAFullDefaultDisplayMatch() {
        assertTrue(DisplayInputGeometry.isMappable(24, geometry(1280, 720)))
        assertFalse(DisplayInputGeometry.isMappable(24, geometry(1080, 2400)))
        assertTrue(DisplayInputGeometry.isMappable(33, geometry(1080, 2400)))
        assertFalse(DisplayInputGeometry.isMappable(34, geometry(1080, 2400).copy(captureWidth = 0, captureHeight = 0)))
        assertTrue(DisplayInputGeometry.isMappable(34, geometry(1080, 2400)))
        assertFalse(DisplayInputGeometry.isMappable(37, geometry(1080, 2400).copy(defaultDisplayRequested = false)))
        assertFalse(DisplayInputGeometry.isMappable(37, geometry(1080, 2400).copy(captureWidth = 720, captureHeight = 1280)))
    }
    @Test fun negotiatedVideoGeometryMapsEdgesAndCenter() {
        for ((w, h) in listOf(1920 to 1080, 720 to 1280, 2560 to 1440)) {
            val value = geometry(w, h, w, h)
            for ((nx, ny) in listOf(0.0 to 0.0, 1.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0, 0.5 to 0.5)) {
                val point = requireNotNull(DisplayInputGeometry.mapVideoPoint(nx, ny, value))
                assertEquals((nx * (w - 1)).toFloat(), point.x, 0.01f)
                assertEquals((ny * (h - 1)).toFloat(), point.y, 0.01f)
            }
        }
        assertTrue(DisplayInputGeometry.isMappable(24, geometry(1080, 1920, 720, 1280)))
    }
    @Test fun mismatchedCaptureRemainsViewOnlyAndRevisionDoesNotChangeCoordinates() {
        val original = geometry(1080, 2400, 1920, 1080)
        assertNull(DisplayInputGeometry.mapVideoPoint(0.5, 0.5, original.copy(captureWidth = 720)))
        val point = requireNotNull(DisplayInputGeometry.mapVideoPoint(0.5, 0.5, original))
        val revised = requireNotNull(DisplayInputGeometry.mapVideoPoint(0.5, 0.5, original.copy(rotation = 1, revision = 2)))
        assertEquals(point, revised)
        assertNull(DisplayInputGeometry.mapVideoPoint(0.5, -0.01, original))
    }
}
