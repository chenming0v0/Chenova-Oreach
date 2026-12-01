// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.journeyapps.barcodescanner.BarcodeView
import io.github.chenming0v0.oreach.android.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/** 在干净的云端 API 33+ AOSP 设备上操作正式 MainActivity 和系统 Photo Picker，不保存界面或二维码。 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class ScanToolsUserPathTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)

    private fun tap(node: UiObject2) {
        var target = node
        while (!target.isClickable && target.parent != null) target = requireNotNull(target.parent)
        check(target.isClickable) { "正式控件不可点击" }
        target.click()
    }
    private fun text(value: String): UiObject2 = requireNotNull(device.wait(Until.findObject(By.text(value)), 15_000)) {
        "未找到预期页面控件"
    }
    private fun skipGuide() {
        device.wait(Until.findObject(By.text("跳过")), 2_000)?.let(::tap)
    }
    private fun openScan() {
        skipGuide()
        text("我的")
        tap(device.findObjects(By.text("我的")).maxBy { it.visibleBounds.centerY() })
        skipGuide()
        var header = text("点击登录")
        while (!header.isClickable && header.parent != null) header = requireNotNull(header.parent)
        val bounds = header.visibleBounds
        val density = context.resources.displayMetrics.density
        // 344 独占的扫码入口还没有名称语义；按原型头像行内唯一右上方小按钮定位，不改视觉文件。
        val entry = device.findObjects(By.pkg(context.packageName).clickable(true)).single {
            val rect = it.visibleBounds
            rect.width() <= 48 * density && rect.height() <= 48 * density &&
                rect.centerX() > bounds.right - 64 * density && rect.centerY() in bounds.top..bounds.bottom
        }
        tap(entry)
        text("扫一扫")
    }
    private fun album() {
        tap(requireNotNull(device.wait(Until.findObject(By.desc("相册")), 10_000)))
    }
    private fun pickerThumbnail(): UiObject2 {
        // 专用设备只导入本测试的一张图片；取消和选择都等系统 Picker 真正进入前台。
        val selector = By.res(Pattern.compile(
            "(?:com\\.android\\.providers\\.media(?:\\.module)?|com\\.google\\.android\\.providers\\.media\\.module):id/icon_thumbnail"))
        assertTrue("需要 AOSP Photo Picker 和本测试导入的单张图片", device.wait(Until.hasObject(selector), 15_000))
        val thumbnail = device.findObjects(selector).single()
        assertEquals(thumbnail.applicationPackage, device.currentPackageName)
        return thumbnail
    }
    private fun selectFixture() {
        tap(pickerThumbnail())
        text("扫到服务器登录码")
    }
    private fun barcode(view: View): BarcodeView? {
        if (view is BarcodeView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) barcode(view.getChildAt(index))?.let { return it }
        return null
    }
    private fun awaitCamera(scenario: ActivityScenario<MainActivity>): BarcodeView {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var camera: BarcodeView? = null
            scenario.onActivity { camera = barcode(it.window.decorView)?.takeIf { view -> view.isPreviewActive } }
            camera?.let { return it }
            SystemClock.sleep(25)
        }
        error("正式扫码相机未恢复预览")
    }
    private fun fixture(): Uri {
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "scan-tools-fixture.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ScanToolsFixture")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        try {
            val bitmap = ScanTestFixtures.qr()
            try { requireNotNull(context.contentResolver.openOutputStream(uri)).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { bitmap.recycle() }
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (failure: Exception) {
            context.contentResolver.delete(uri, null, null)
            throw failure
        }
    }

    @Test fun realPickerCancelRescanAndExplicitServerConfirmation() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val uri = fixture()
        device.setOrientationNatural()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openScan()
                val beforeBackground = awaitCamera(scenario)
                scenario.moveToState(Lifecycle.State.CREATED)
                instrumentation.runOnMainSync { assertNull(beforeBackground.cameraInstance) }
                scenario.moveToState(Lifecycle.State.RESUMED)
                val originalCamera = awaitCamera(scenario)
                assertNotSame(beforeBackground, originalCamera)
                album()
                pickerThumbnail()
                instrumentation.runOnMainSync { assertNull(originalCamera.cameraInstance) }
                device.pressBack()
                text("已取消选择图片")
                val afterCancel = awaitCamera(scenario)
                assertNotSame(originalCamera, afterCancel)
                album(); selectFixture()
                assertFalse(device.hasObject(By.text("服务器地址")))
                instrumentation.runOnMainSync { assertNull(afterCancel.cameraInstance) }
                tap(text("重新扫描"))
                val afterRescan = awaitCamera(scenario)
                assertNotSame(afterCancel, afterRescan)
                album(); selectFixture()
                instrumentation.runOnMainSync { assertNull(afterRescan.cameraInstance) }
                tap(text("添加服务器"))
                text("服务器地址")
                text("证书指纹（SHA-256）")
                assertFalse(device.hasObject(By.text("扫到服务器登录码")))
            }
        } finally {
            device.unfreezeRotation()
            context.contentResolver.delete(uri, null, null)
        }
    }
}
