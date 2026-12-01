// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.hardware.Camera
import android.os.Handler
import android.os.Looper
import com.journeyapps.barcodescanner.BarcodeView

/** JourneyApps 的 setTorch 无完成回调；同一相机队列中的后续参数读取才是实际状态。 */
@Suppress("DEPRECATION")
internal class AndroidScanTorch(
    private val camera: BarcodeView,
    private val usable: () -> Boolean,
    private val onState: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var timeout: Runnable? = null
    private var known = false
    private var supported = false
    private var enabled = false
    private var pending = false

    fun previewStarted() {
        clear()
        readState(null)
    }

    fun toggle() {
        if (!usable() || !camera.isPreviewActive) {
            onError("相机尚未就绪，暂时无法使用手电筒")
            return
        }
        if (pending) {
            onError("正在读取手电筒状态，请稍候")
            return
        }
        if (!known) {
            readState(null)
            onError("正在读取手电筒状态，请稍候")
            return
        }
        if (!supported) {
            onError("当前扫码摄像头不支持手电筒")
            return
        }
        val requested = !enabled
        camera.setTorch(requested)
        readState(requested)
    }

    private fun readState(expected: Boolean?) {
        val instance = camera.cameraInstance ?: return
        val request = ++generation
        pending = true
        val expired = Runnable {
            if (request == generation && camera.cameraInstance === instance && usable()) {
                // 无法验证时释放相机，避免留下状态不明的灯。
                clear()
                camera.stopDecoding()
                camera.pause()
                onError("无法确认手电筒状态，相机已停止，请返回后重试")
            }
        }
        timeout = expired
        main.postDelayed(expired, 3_000)
        instance.changeCameraParameters { parameters ->
            val modes = parameters.supportedFlashModes.orEmpty()
            val supportsTorch = Camera.Parameters.FLASH_MODE_TORCH in modes && Camera.Parameters.FLASH_MODE_OFF in modes
            val actual = parameters.flashMode == Camera.Parameters.FLASH_MODE_TORCH || parameters.flashMode == Camera.Parameters.FLASH_MODE_ON
            main.post {
                if (request == generation && camera.cameraInstance === instance && usable()) {
                    main.removeCallbacks(expired)
                    timeout = null
                    pending = false
                    known = true
                    supported = supportsTorch
                    enabled = actual
                    onState(actual)
                    if (expected != null && actual != expected) onError("相机未能切换手电筒，请重试")
                }
            }
            parameters
        }
    }

    fun clear() {
        generation++
        timeout?.let(main::removeCallbacks)
        timeout = null
        pending = false
        known = false
        supported = false
        enabled = false
        // 同时清除 BarcodeView 保存的请求值，旋转或恢复时不会重新点亮。
        camera.setTorch(false)
        onState(false)
    }
}
