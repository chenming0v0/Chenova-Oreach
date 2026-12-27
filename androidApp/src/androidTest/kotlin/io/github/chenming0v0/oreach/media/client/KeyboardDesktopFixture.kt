// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Surface
import org.json.JSONObject

/** 键盘截图的远端桌面夹具：把底部输入框送入正式视频纹理通道，并接收正式输入事件。 */
internal class KeyboardDesktopFixture {
    val field = RectF(260f, 608f, 1020f, 672f)
    var focused = false
        private set
    var text = ""
        private set
    var clicks = 0
        private set
    private var x = 0.5f
    private var y = 0.5f
    private var output: Surface? = null
    private var stream: VideoFrameFeed.Stream? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun attach(surface: Surface) {
        stream = VideoFrameFeed.begin(surface, 1280, 720, 30)
        output = VideoFrameFeed.decoderSurface(surface)
    }

    fun detach() {
        stream?.stop()
        stream = null
        output = null
    }

    fun accept(event: JSONObject) {
        when (event.getString("kind")) {
            "mouse_virtual" -> { x = event.getDouble("x").toFloat(); y = event.getDouble("y").toFloat() }
            "mouse_button" -> if (event.getString("action") == "down" && event.getString("button") == "left") {
                focused = field.contains(x * 1279f, y * 719f)
                clicks++
            }
            "utf8_text" -> if (focused) text += event.getString("text")
        }
    }

    fun draw(): Boolean {
        val surface = output?.takeIf { it.isValid } ?: return false
        val canvas = surface.lockCanvas(null)
        try {
            canvas.scale(canvas.width / 1280f, canvas.height / 720f)
            canvas.drawColor(Color.rgb(18, 29, 45))
            rect(canvas, RectF(28f, 28f, 1252f, 690f), Color.rgb(239, 243, 248))
            rect(canvas, RectF(28f, 28f, 1252f, 84f), Color.rgb(37, 53, 75))
            label(canvas, "远端桌面测试场景 · 底部输入框", 52f, 65f, 24f, Color.WHITE)
            label(canvas, "键盘避让验证", 72f, 140f, 32f, Color.rgb(25, 48, 72))
            label(canvas, "先移动鼠标点中下方输入框，再打开手机键盘", 72f, 184f, 24f, Color.DKGRAY)
            for (i in 0..5) {
                rect(canvas, RectF(72f, 218f + i * 46f, 1208f, 250f + i * 46f),
                    if (i % 2 == 0) Color.rgb(221, 231, 243) else Color.rgb(231, 238, 247))
                label(canvas, "正文 ${i + 1}   保持文字大小，移动画面以露出输入位置", 90f, 242f + i * 46f, 20f, Color.rgb(75, 93, 115))
            }
            label(canvas, "底部输入框", field.left, field.top - 18f, 24f, Color.rgb(25, 48, 72))
            rect(canvas, field, if (focused) Color.rgb(38, 126, 245) else Color.rgb(142, 157, 177))
            rect(canvas, RectF(field.left + 3f, field.top + 3f, field.right - 3f, field.bottom - 3f), Color.WHITE)
            label(canvas, if (text.isEmpty()) "在这里输入，位置接近桌面底边" else text,
                field.left + 20f, field.top + 42f, 24f, if (text.isEmpty()) Color.GRAY else Color.BLACK)
            if (focused) rect(canvas, RectF(638f, 624f, 641f, 657f), Color.rgb(38, 126, 245))
            return true
        } finally { surface.unlockCanvasAndPost(canvas) }
    }

    private fun rect(canvas: Canvas, rect: RectF, color: Int) {
        paint.color = color
        canvas.drawRect(rect, paint)
    }

    private fun label(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int) {
        paint.color = color; paint.textSize = size
        canvas.drawText(text, x, y, paint)
    }
}
