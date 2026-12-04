// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.ByteArrayOutputStream

/** 仅用于云端测试的公开虚构服务器配置；不使用账号、令牌或真实凭据。 */
internal object ScanTestFixtures {
    val server = """{"url":"https://scan.example.invalid","fingerprint":"${"ab".repeat(32)}","name":"扫码测试"}"""
    fun qr(width: Int = 512, height: Int = width, inverted: Boolean = false): Bitmap {
        val bits = QRCodeWriter().encode(server, BarcodeFormat.QR_CODE, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = if (bits[x, y] != inverted) Color.BLACK else Color.WHITE
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        return bitmap
    }
    fun png(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use {
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        it.toByteArray()
    }
}
