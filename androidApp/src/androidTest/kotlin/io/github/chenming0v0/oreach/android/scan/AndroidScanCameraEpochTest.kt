// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.graphics.ImageFormat
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.Result
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.SourceData
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 在主线程注入真实库可能迟到的回调，验证生产 owner 的相机身份隔离。 */
@RunWith(AndroidJUnit4::class)
class AndroidScanCameraEpochTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private class View : ScanBarcodeView(InstrumentationRegistry.getInstrumentation().targetContext) {
        lateinit var listener: CameraPreview.StateListener
        lateinit var result: BarcodeCallback
        var opens = 0
        override fun addStateListener(listener: CameraPreview.StateListener) {
            this.listener = listener
            super.addStateListener(listener)
        }
        override fun decodeContinuous(callback: BarcodeCallback) { result = callback }
        override fun resume() { if (!retired) opens++ }
        fun emit() = result.barcodeResult(BarcodeResult(Result("fixture", null, null, BarcodeFormat.QR_CODE),
            SourceData(ByteArray(6), 2, 2, ImageFormat.NV21, 0)))
    }
    private fun controller(results: MutableList<String>, errors: MutableList<String>) = AndroidScanCamera(
        FrameLayout(instrumentation.targetContext), { true }, { true }, {}, { results += it }, { errors += it }, {}, { View() })

    @Test fun oldResultsAndErrorsCannotReachReplacementCamera() {
        main {
            val results = mutableListOf<String>()
            val errors = mutableListOf<String>()
            val camera = controller(results, errors)
            try {
                camera.resume()
                val old = camera.view as View
                camera.pause()
                camera.resume()
                val next = camera.view as View
                old.resume()
                old.emit()
                old.listener.cameraError(IllegalStateException("旧相机错误"))
                assertEquals(1, old.opens)
                assertSame(next, camera.view)
                assertTrue(results.isEmpty())
                assertTrue(errors.isEmpty())
                next.emit()
                assertEquals(listOf("fixture"), results)
            } finally { camera.dispose() }
        }
    }

    @Test fun rotationRestartsOnceButCameraErrorCancelsQueuedRestart() {
        lateinit var camera: AndroidScanCamera
        lateinit var old: View
        val errors = mutableListOf<String>()
        main {
            camera = controller(mutableListOf(), errors)
            camera.resume()
            old = camera.view as View
            old.pause()
            old.resume()
        }
        try {
            instrumentation.waitForIdleSync()
            main {
                val next = camera.view as View
                assertNotSame(old, next)
                assertEquals(1, old.opens)
                assertEquals(1, next.opens)
                next.pause()
                next.listener.cameraError(IllegalStateException("当前相机错误"))
            }
            instrumentation.waitForIdleSync()
            main {
                assertNull(camera.view)
                assertEquals(1, errors.size)
                camera.resume()
                assertNull(camera.view)
            }
        } finally { main { camera.dispose() } }
    }
}
