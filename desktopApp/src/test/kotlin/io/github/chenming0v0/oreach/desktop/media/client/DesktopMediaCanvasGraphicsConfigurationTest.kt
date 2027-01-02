// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import java.awt.GraphicsConfiguration
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class DesktopMediaCanvasGraphicsConfigurationTest {
    private fun actualGraphicsConfiguration(imageType: Int): GraphicsConfiguration {
        val graphics = BufferedImage(1, 1, imageType).createGraphics()
        return try {
            requireNotNull(graphics.deviceConfiguration)
        } finally {
            graphics.dispose()
        }
    }

    @Test
    fun componentConfigurationWinsAndWindowConfigurationReplacesTheCache() {
        val componentConfiguration = actualGraphicsConfiguration(BufferedImage.TYPE_INT_RGB)
        val windowConfiguration = actualGraphicsConfiguration(BufferedImage.TYPE_INT_ARGB)
        assertNotSame(componentConfiguration, windowConfiguration)
        val fallback = DesktopGraphicsConfigurationFallback()

        assertSame(componentConfiguration, fallback.resolve(component = componentConfiguration, window = windowConfiguration))
        assertSame(windowConfiguration, fallback.resolve(component = null, window = windowConfiguration))
        assertSame(windowConfiguration, fallback.resolve(component = null, window = null))

        fallback.clear()

        assertNull(fallback.resolve(component = null, window = null))
    }

    @Test
    fun actualBufferedImageConfigurationSeedsAndClearsFallback() {
        val configuration = actualGraphicsConfiguration(BufferedImage.TYPE_INT_ARGB)
        val fallback = DesktopGraphicsConfigurationFallback()

        assertSame(configuration, fallback.resolve(component = null, window = configuration))
        assertSame(configuration, fallback.resolve(component = null, window = null))

        fallback.clear()

        assertNull(fallback.resolve(component = null, window = null))
    }

    @Test
    fun unattachedCanvasDoesNotInventAGraphicsConfiguration() {
        val canvas = object : DesktopMediaCanvas() {}

        assertNull(canvas.graphicsConfiguration)
    }
}
