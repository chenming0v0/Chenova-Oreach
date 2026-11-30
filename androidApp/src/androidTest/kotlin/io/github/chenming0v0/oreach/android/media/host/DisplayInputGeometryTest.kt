// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import org.junit.Assert.*
import org.junit.Test

class DisplayInputGeometryTest {
    @Test fun mapsLandscapeAndPortraitContentAndRejectsLetterbox() {
        val landscape = DisplayInputGeometry.mapVideoPoint(0.5, 0.5, 1920, 1080)
        assertNotNull(landscape)
        assertEquals(959.25f, landscape!!.x, 1f)
        assertEquals(539.25f, landscape.y, 1f)

        val portrait = DisplayInputGeometry.mapVideoPoint(0.5, 0.5, 1080, 2400)
        assertNotNull(portrait)
        assertEquals(538.33f, portrait!!.x, 1.5f)
        assertEquals(1198.33f, portrait.y, 1.5f)
        assertNull(DisplayInputGeometry.mapVideoPoint(0.1, 0.5, 1080, 2400))
        assertNull(DisplayInputGeometry.mapVideoPoint(Double.NaN, 0.5, 1920, 1080))
    }

    @Test fun apiVersionRulesRequireAFullDefaultDisplayMatch() {
        assertTrue(DisplayInputGeometry.isMappable(24, 1280, 720, 1280, 720, true))
        assertFalse(DisplayInputGeometry.isMappable(24, 1080, 2400, 1080, 2400, true))
        assertTrue(DisplayInputGeometry.isMappable(33, 1080, 2400, 1080, 2400, true))
        assertFalse(DisplayInputGeometry.isMappable(34, 0, 0, 1080, 2400, true))
        assertTrue(DisplayInputGeometry.isMappable(34, 1080, 2400, 1080, 2400, true))
        assertFalse(DisplayInputGeometry.isMappable(37, 1080, 2400, 1080, 2400, false))
        assertFalse(DisplayInputGeometry.isMappable(37, 720, 1280, 1080, 2400, true))
    }
}
