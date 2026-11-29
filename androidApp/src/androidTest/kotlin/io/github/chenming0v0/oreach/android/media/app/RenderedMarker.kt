// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import org.json.JSONArray
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object RenderedMarker {
    fun media(root: View): AndroidMediaView? {
        if (root is AndroidMediaView) return root
        if (root is ViewGroup) for (index in 0 until root.childCount) media(root.getChildAt(index))?.let { return it }
        return null
    }
    fun copy(view: AndroidMediaView): Bitmap {
        val bitmap = Bitmap.createBitmap(view.surfaceView.width, view.surfaceView.height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1); var status = -1
        PixelCopy.request(view.surfaceView, bitmap, { status = it; latch.countDown() }, Handler(Looper.getMainLooper()))
        check(latch.await(5, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS) { "PixelCopy 未取得真实 Surface 帧：$status" }
        return bitmap
    }
    data class Value(val nonce: String, val frame: Long, val clicks: Long, val textHash: Int)
    fun decode(bitmap: Bitmap, rect: JSONArray): Value {
        val bits = (0 until 256).joinToString("") { i ->
            val x = ((rect.getDouble(0) + (i % 16 + 0.5) / 16 * rect.getDouble(2)) * bitmap.width).toInt()
            val y = ((rect.getDouble(1) + (i / 16 + 0.5) / 16 * rect.getDouble(3)) * bitmap.height).toInt()
            val pixel = bitmap.getPixel(x, y)
            if (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel) > 384) "1" else "0"
        }
        fun number(from: Int, count: Int) = java.math.BigInteger(bits.substring(from, from + count), 2).toLong()
        check(number(0, 16) == 0x67A5L) { "真实视频帧中没有可识别的夹具标记" }
        return Value(UUID(number(16, 64), number(80, 64)).toString(), number(144, 32), number(176, 16), number(192, 32).toInt())
    }
}
