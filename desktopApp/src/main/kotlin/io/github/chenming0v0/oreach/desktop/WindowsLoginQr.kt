// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.github.chenming0v0.oreach.ui.desktop.DesktopQrPixels

internal fun encodeWindowsLoginQr(text: String): DesktopQrPixels {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 1, 1)
    val size = matrix.width
    return DesktopQrPixels(size, BooleanArray(size * size) { i -> matrix[i % size, i / size] })
}
