// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import java.awt.Canvas
import java.awt.GraphicsConfiguration
import javax.swing.SwingUtilities

/** Preserves the last valid configuration only while a heavyweight peer is being removed. */
internal class DesktopGraphicsConfigurationFallback {
    private var lastGraphicsConfiguration: GraphicsConfiguration? = null

    fun resolve(
        component: GraphicsConfiguration?,
        window: GraphicsConfiguration?,
    ): GraphicsConfiguration? {
        (component ?: window)?.let {
            lastGraphicsConfiguration = it
            return it
        }
        return lastGraphicsConfiguration
    }

    fun clear() {
        lastGraphicsConfiguration = null
    }
}

/** Keeps an attached heavyweight peer's configuration available during deferred peer teardown. */
internal abstract class DesktopMediaCanvas : Canvas() {
    private val graphicsConfigurationFallback = DesktopGraphicsConfigurationFallback()

    override fun getGraphicsConfiguration(): GraphicsConfiguration? {
        super.getGraphicsConfiguration()?.let { return graphicsConfigurationFallback.resolve(it, null) }
        val window = SwingUtilities.getWindowAncestor(this)?.graphicsConfiguration
        return graphicsConfigurationFallback.resolve(null, window)
    }

    override fun addNotify() {
        super.addNotify()
        getGraphicsConfiguration()
    }

    override fun removeNotify() {
        super.removeNotify()
        graphicsConfigurationFallback.clear()
    }
}
