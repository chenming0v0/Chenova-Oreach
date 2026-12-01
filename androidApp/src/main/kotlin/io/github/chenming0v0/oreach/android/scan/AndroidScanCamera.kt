// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.CameraPreview

internal class AndroidScanCamera(
    private val camera: BarcodeView,
    private val permitted: () -> Boolean,
    private val foreground: () -> Boolean,
    private val permissionLost: () -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit,
    onTorch: (Boolean) -> Unit,
) : ScanCameraControl {
    private var running = false
    private var disposed = false
    private var failed = false
    private val torch = AndroidScanTorch(camera, { running && !disposed && permitted() && foreground() }, onTorch, onError)

    init {
        camera.addStateListener(object : CameraPreview.StateListener {
            override fun previewSized() = Unit
            override fun previewStarted() {
                if (running && !disposed && permitted() && foreground()) torch.previewStarted()
                else pause()
            }
            override fun previewStopped() { torch.clear() }
            override fun cameraClosed() = Unit
            override fun cameraError(error: Exception) {
                if (!disposed && running) {
                    failed = true
                    pause()
                    onError("相机启动失败，请返回后重试或检查相机占用")
                }
            }
        })
    }

    override fun resume() {
        if (disposed || failed || !foreground()) return
        if (!permitted()) {
            pause()
            permissionLost()
            onError("没有相机权限，允许后就能扫码，也可以从相册选择图片")
            return
        }
        if (running) return
        running = true
        camera.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult) {
                if (running && !disposed && permitted() && foreground()) result.text?.let(onResult)
            }
        })
        try { camera.resume() }
        catch (_: Exception) {
            failed = true
            pause()
            onError("无法打开相机，请检查权限或相机占用，也可以从相册选择图片")
        }
    }

    override fun pause() {
        running = false
        torch.clear()
        camera.stopDecoding()
        if (camera.cameraInstance != null) camera.pause()
    }

    override fun toggleTorch() {
        if (!permitted()) {
            pause()
            permissionLost()
            onError("手电筒需要相机权限")
        } else torch.toggle()
    }

    fun dispose() {
        disposed = true
        pause()
    }
}
