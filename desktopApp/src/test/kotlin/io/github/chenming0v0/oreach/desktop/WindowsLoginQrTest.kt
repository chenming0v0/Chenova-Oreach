// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsLoginQrTest {
    @Test fun generatedQrIsDecodableByTheSameCodecAsThePhoneScanner() {
        val text = "ornova://desktop-login/" + "ab".repeat(16)
        val modules = encodeWindowsLoginQr(text)
        val size = modules.size * 4
        val pixels = IntArray(size * size) { index ->
            if (modules.darkAt((index % size) / 4, (index / size) / 4)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, pixels)))
        assertEquals(text, QRCodeReader().decode(bitmap).text)
    }
}
