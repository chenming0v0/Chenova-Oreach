// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.CameraPreview

internal class AndroidScanCamera(
    private val container: FrameLayout,
    private val permitted: () -> Boolean,
    private val foreground: () -> Boolean,
    private val permissionLost: () -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onTorch: (Boolean) -> Unit,
    private val createView: () -> ScanBarcodeView = { ScanBarcodeView(container.context) },
) : ScanCameraControl {
    private val main = Handler(Looper.getMainLooper())
    private var running = false
    private var disposed = false
    private var failed = false
    private var torch: AndroidScanTorch? = null
    var view: ScanBarcodeView? = null
        private set

    private fun usable(camera: ScanBarcodeView) = view === camera && !camera.retired &&
        running && !disposed && permitted() && foreground()

    private fun fail(camera: ScanBarcodeView, message: String) {
        if (view !== camera || disposed || !running) return
        failed = true
        pause()
        onError(message)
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
        val camera = createView()
        view = camera
        running = true
        val light = AndroidScanTorch(camera, { usable(camera) }, onTorch, onError) {
            fail(camera, "无法确认手电筒状态，相机已停止，请返回后重试")
        }
        torch = light
        camera.addStateListener(object : CameraPreview.StateListener {
            override fun previewSized() = Unit
            override fun previewStarted() {
                if (usable(camera)) light.previewStarted()
                else if (view === camera) pause()
            }
            override fun previewStopped() {
                if (view !== camera) return
                light.clear()
                // JourneyApps 旋转会同步 pause/resume；旧 View 拒绝 resume，下一轮再挂新 View。
                main.post {
                    if (view === camera && running && !disposed && !failed) {
                        pause()
                        resume()
                    }
                }
            }
            override fun cameraClosed() = Unit
            override fun cameraError(error: Exception) {
                fail(camera, "相机启动失败，请返回后重试或检查相机占用")
            }
        })
        camera.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult) {
                if (usable(camera)) result.text?.let(onResult)
            }
        })
        container.addView(camera, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        try { camera.resume() }
        catch (_: Exception) {
            fail(camera, "无法打开相机，请检查权限或相机占用，也可以从相册选择图片")
        }
    }

    override fun pause() {
        running = false
        val previous = view
        view = null
        torch?.clear()
        torch = null
        previous?.pause()
        previous?.let(container::removeView)
    }

    override fun toggleTorch() {
        if (!permitted()) {
            pause()
            permissionLost()
            onError("手电筒需要相机权限")
        } else {
            val light = torch
            if (light == null) onError("相机尚未就绪，暂时无法使用手电筒")
            else light.toggle()
        }
    }

    fun dispose() {
        disposed = true
        pause()
        main.removeCallbacksAndMessages(null)
    }
}
