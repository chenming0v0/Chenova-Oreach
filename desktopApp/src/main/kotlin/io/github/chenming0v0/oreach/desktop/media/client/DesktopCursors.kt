// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Point
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.geom.Path2D
import java.awt.image.BufferedImage

/** 只设置视频组件的系统合成光标，位置更新独立于 SDL 和网络。 */
internal object DesktopCursors {
    val arrow by lazy { create(visible = true) }
    val hidden by lazy { create(visible = false) }

    private fun create(visible: Boolean): Cursor = runCatching {
        val toolkit = Toolkit.getDefaultToolkit()
        val size = toolkit.getBestCursorSize(32, 32)
        val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
        if (visible) {
            val shape = Path2D.Double().apply {
                moveTo(0.5, 0.5); lineTo(0.5, 21.5); lineTo(6.0, 16.0); lineTo(10.0, 25.0)
                lineTo(14.0, 23.0); lineTo(10.0, 14.0); lineTo(18.0, 14.0); closePath()
            }
            val g = image.createGraphics()
            try {
                g.scale(size.width / 32.0, size.height / 32.0)
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.color = Color.WHITE
                g.fill(shape)
                g.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.color = Color.BLACK
                g.draw(shape)
            } finally { g.dispose() }
        }
        toolkit.createCustomCursor(image, Point(0, 0), if (visible) "oreach-remote-pointer" else "oreach-hidden-pointer")
    }.getOrElse { Cursor.getDefaultCursor() }
}
