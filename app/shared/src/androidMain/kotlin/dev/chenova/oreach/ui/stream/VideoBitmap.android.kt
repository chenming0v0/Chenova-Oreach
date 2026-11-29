// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.stream

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

actual fun rgbaToImageBitmap(width: Int, height: Int, rgba: ByteArray): ImageBitmap {
    val pixels = IntArray(width * height)
    var src = 0
    for (index in pixels.indices) {
        val r = rgba[src].toInt() and 0xFF
        val g = rgba[src + 1].toInt() and 0xFF
        val b = rgba[src + 2].toInt() and 0xFF
        val a = rgba[src + 3].toInt() and 0xFF
        pixels[index] = (a shl 24) or (r shl 16) or (g shl 8) or b
        src += 4
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}
