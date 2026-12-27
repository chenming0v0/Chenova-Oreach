// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** 箭尖是点击热点，黑色轮廓使指针在白色和深色桌面上都可见。 */
internal class CursorPainter(private val density: Float) {
    private val arrow = Path().apply {
        moveTo(0f, 0f)
        lineTo(0f, 17f)
        lineTo(4.5f, 12.5f)
        lineTo(8f, 20f)
        lineTo(11f, 18.5f)
        lineTo(7.5f, 11f)
        lineTo(14f, 11f)
        close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.5f
        color = Color.BLACK
    }

    fun draw(canvas: Canvas, frame: RectF, cursor: VirtualCursor) {
        if (!cursor.visible || frame.isEmpty) return
        val saved = canvas.save()
        canvas.clipRect(frame)
        canvas.translate(cursor.screenX(frame.left, frame.width()), cursor.screenY(frame.top, frame.height()))
        canvas.scale(density, density)
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, outline)
        canvas.restoreToCount(saved)
    }
}
