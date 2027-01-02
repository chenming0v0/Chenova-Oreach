// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture

import io.github.chenming0v0.oreach.android.media.host.CaptureGeometry
import io.github.chenming0v0.oreach.android.media.host.DisplayInputGeometry
import org.junit.Assert.*
import org.junit.Test

class MirrorViewportTest {
    @Test fun portraitMirrorKeepsAspectAndRejectsBlackMargins() {
        val area = MirrorViewport.fit(1080, 1920, 1280, 720)
        assertEquals(MirrorViewport.Bounds(437, 0, 842, 720), area)
        val geometry = CaptureGeometry(1280, 720, 1080, 1920, 1080, 1920, 0, 1, aspectFit = true)
        assertTrue(DisplayInputGeometry.isMappable(26, geometry))
        assertFalse(DisplayInputGeometry.isMappable(26, geometry.copy(aspectFit = false)))
        assertNull(DisplayInputGeometry.mapVideoPoint(0.1, 0.5, geometry))
        val center = requireNotNull(DisplayInputGeometry.mapVideoPoint(0.5, 0.5, geometry))
        assertEquals(540f, center.x, 2f)
        assertEquals(960f, center.y, 2f)
    }
    @Test fun rotationUsesUpdatedSourceDimensions() {
        assertEquals(MirrorViewport.Bounds(0, 0, 1280, 720), MirrorViewport.fit(1920, 1080, 1280, 720))
        val rotated = CaptureGeometry(1280, 720, 1920, 1080, 1920, 1080, 1, 2, aspectFit = true)
        assertTrue(DisplayInputGeometry.isMappable(26, rotated))
        val mismatched = rotated.copy(captureWidth = 1080, captureHeight = 1920)
        assertTrue(DisplayInputGeometry.isMappable(37, mismatched))
        val scaledCenter = requireNotNull(DisplayInputGeometry.mapVideoPoint(0.5, 0.5, mismatched))
        assertEquals(960f, scaledCenter.x, 3f)
        assertEquals(540f, scaledCenter.y, 3f)
        assertFalse(DisplayInputGeometry.isMappable(37, rotated.copy(captureWidth = 0)))
        assertFalse(DisplayInputGeometry.isMappable(37, rotated.copy(displayHeight = 0)))
    }
}
