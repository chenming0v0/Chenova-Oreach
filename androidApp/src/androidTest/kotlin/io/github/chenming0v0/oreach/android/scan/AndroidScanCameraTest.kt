// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.Camera
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 需要真正云端 Android 摄像头；scanRequireTorch=true 时必须有可回读的真实闪光灯。 */
@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class AndroidScanCameraTest {
    private class Harness(cameraId: Int? = null, initialPermission: Boolean = true) : AutoCloseable {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val scenario: ActivityScenario<MainActivity>
        lateinit var container: FrameLayout
        val view get() = requireNotNull(controller.view)
        lateinit var controller: AndroidScanCamera
        var allowed = initialPermission
        var torch = false
        var permissionLost = false
        val errors = mutableListOf<String>()
        init {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
            scenario = ActivityScenario.launch(MainActivity::class.java)
            scenario.onActivity { activity ->
                container = FrameLayout(activity)
                activity.addContentView(container, FrameLayout.LayoutParams(400, 400))
                controller = AndroidScanCamera(container,
                    { allowed && context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED },
                    { activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
                    { permissionLost = true }, {}, { errors += it }, { torch = it },
                    { ScanBarcodeView(activity).apply {
                        if (cameraId != null) cameraSettings.requestedCameraId = cameraId
                    } })
                controller.resume()
            }
        }
        fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
        fun await(condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (SystemClock.elapsedRealtime() < deadline) {
                var ready = false
                main { ready = condition() }
                if (ready) return
                SystemClock.sleep(20)
            }
            error("扫码相机条件等待超时")
        }
        fun flash(): Pair<List<String>, String?> {
            val result = CompletableDeferred<Pair<List<String>, String?>>()
            main {
                requireNotNull(view.cameraInstance).changeCameraParameters { parameters ->
                    result.complete(parameters.supportedFlashModes.orEmpty() to parameters.flashMode)
                    parameters
                }
            }
            return runBlocking { withTimeout(5_000) { result.await() } }.also { instrumentation.waitForIdleSync() }
        }
        override fun close() {
            main { controller.dispose(); (container.parent as? ViewGroup)?.removeView(container) }
            scenario.close()
        }
    }

    @Test fun actualDriverReadbackAndPauseReleaseAgreeWithToolState() = Harness().use { h ->
        h.await { h.view.isPreviewActive }
        val modes = h.flash().first
        val supported = Camera.Parameters.FLASH_MODE_TORCH in modes && Camera.Parameters.FLASH_MODE_OFF in modes
        val requireTorch = InstrumentationRegistry.getArguments().getString("scanRequireTorch") == "true"
        if (requireTorch) assertTrue("此验收要求配备真实闪光灯的云端设备", supported)
        h.main { h.controller.toggleTorch() }
        if (supported) {
            h.await { h.torch }
            assertTrue(h.flash().second in listOf(Camera.Parameters.FLASH_MODE_TORCH, Camera.Parameters.FLASH_MODE_ON))
            h.main { h.controller.toggleTorch() }
            h.await { !h.torch }
            assertEquals(Camera.Parameters.FLASH_MODE_OFF, h.flash().second)
            h.main { h.controller.toggleTorch() }
            h.await { h.torch }
        } else {
            h.await { h.errors.any { it.contains("不支持手电筒") } }
            assertFalse(h.torch)
        }
        var old: com.journeyapps.barcodescanner.camera.CameraInstance? = null
        h.main { old = h.view.cameraInstance; h.controller.pause(); assertFalse(h.torch); assertNull(h.controller.view) }
        h.await { requireNotNull(old).isCameraClosed }
        h.main { h.controller.resume() }
        h.await { h.view.isPreviewActive }
        assertFalse(h.flash().second in listOf(Camera.Parameters.FLASH_MODE_TORCH, Camera.Parameters.FLASH_MODE_ON))
        val beforeRotation = h.view
        h.main {
            // 复现库内部旋转的同步 pause/resume，旧 View 必须保持关闭。
            beforeRotation.pause()
            beforeRotation.resume()
            assertNull(beforeRotation.cameraInstance)
        }
        h.await { h.controller.view != null && h.view !== beforeRotation && h.view.isPreviewActive }
        assertFalse(h.flash().second in listOf(Camera.Parameters.FLASH_MODE_TORCH, Camera.Parameters.FLASH_MODE_ON))
    }

    @Test fun deniedPermissionNeverOpensCameraAndRevocationClosesIt() {
        Harness(initialPermission = false).use { h -> h.main {
            assertTrue(h.permissionLost)
            assertNull(h.controller.view)
            assertFalse(h.torch)
        } }
        Harness().use { h ->
            h.await { h.view.isPreviewActive }
            h.main {
                // 实际系统撤权会终止进程；这里验证下一次操作发现撤权时的生产关闭路径。
                h.allowed = false
                h.controller.toggleTorch()
                assertTrue(h.permissionLost)
                assertNull(h.controller.view)
                assertFalse(h.torch)
            }
        }
    }

    @Test fun unavailableCameraReportsFailureAndNeverEnablesTorch() = Harness(cameraId = Int.MAX_VALUE).use { h ->
        h.await { h.errors.isNotEmpty() }
        h.main { assertFalse(h.torch); assertNull(h.controller.view) }
    }
}
