// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.content.Context
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory

/** 库的消息队列不携带相机代次；停用后的 View 永不重开，旋转也由 owner 创建新 View。 */
internal open class ScanBarcodeView(context: Context) : BarcodeView(context) {
    var retired = false
        private set

    init {
        decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
        setUseTextureView(true)
        marginFraction = 0.05
    }

    override fun resume() {
        if (!retired) super.resume()
    }

    override fun pause() {
        retired = true
        stopDecoding()
        super.pause()
    }
}
