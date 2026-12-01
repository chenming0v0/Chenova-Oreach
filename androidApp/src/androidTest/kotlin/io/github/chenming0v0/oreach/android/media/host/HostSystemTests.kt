// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * 装配 owner 实现此入口：操作真实 Activity、系统授权框和媒体管理器。
 * 实现类名由 instrumentation 参数 hostHarness 提供；缺失即失败，禁止替换生成码流。
 */
interface HostDeviceHarness {
    fun consent(approve: Boolean): HostConsentObservation
    fun consentWithAudioDenied(): HostConsentObservation
    fun consentViewOnly(): HostConsentObservation
    fun streamFor(nonce: String, durationMs: Long): HostStreamObservation
    fun stop(): HostStopObservation
    fun reuseConsumedConsentIsRejected(): Boolean
    fun rotateAndObserveReconsent(): Boolean
    fun disableAccessibilityAndSendInput(): Boolean
    fun disconnectAndAwaitClosed(): HostStopObservation
    fun observeProtectedContent(): Boolean
    fun close()
    fun duplicateRouteAndContextAreRejected(): Boolean
    fun cancelPendingPermissionAndCheck(): Boolean
    fun frameworkStopAndAwaitOwnerReleased(): HostStopObservation
}
data class HostConsentObservation(
    val permissionDenied: Boolean,
    val ready: Boolean,
    val captureId: Long,
    val sdk: Int = 0,
    val inputMappable: Boolean = false,
    val inputAvailable: Boolean = false,
    val audioCapture: Boolean = false,
    val captureWidth: Int = 0,
    val captureHeight: Int = 0,
    val displayWidth: Int = 0,
    val displayHeight: Int = 0,
    val rotationDegrees: Int = 0,
    val resizeCallbacks: Int = 0,
    val inputDetail: String = "",
    val appDetail: String = "",
    val virtualDisplayCreations: Int = 0,
    val virtualDisplayId: Int = -1,
)
data class HostStreamObservation(
    val captureSource: String,
    val clientDecodeSource: String,
    val nonceSeenOnClient: String,
    val renderedFrameIndices: List<Long>,
    val renderedDurationMs: Long,
    val buttonChangedViaGameStream: Boolean,
    val textChangedViaGameStream: Boolean,
    val evidenceDirectory: String,
)
data class HostStopObservation(val closed: Boolean, val oldCaptureRejected: Boolean,
    val oldGenerationInputRejected: Boolean, val captureId: Long = 0)

class HostSystemTests {
    private lateinit var harness: HostDeviceHarness
    @Before fun loadRealIntegration() {
        val name = InstrumentationRegistry.getArguments().getString("hostHarness")
            ?: error("必须传入连接真实 Activity/媒体管理器的 hostHarness；不能跳过或返回假成功")
        harness = Class.forName(name).getDeclaredConstructor().newInstance() as HostDeviceHarness
    }
    @org.junit.After fun cleanup() { if (::harness.isInitialized) harness.close() }
    private fun assertClosed(result: HostStopObservation) {
        assertTrue(result.closed); assertTrue(result.oldCaptureRejected); assertTrue(result.oldGenerationInputRejected)
    }
    @Test fun deniedConsentNeverBecomesReady() {
        val result = harness.consent(false)
        assertTrue(result.permissionDenied); assertFalse(result.ready); assertEquals(0L, result.captureId)
    }
    @Test fun realThirtySecondCaptureAndInputThenRestart() {
        check(Build.VERSION.SDK_INT >= 24)
        val audioRequested = InstrumentationRegistry.getArguments().getString("audio") == "true"
        val first = if (!audioRequested && Build.VERSION.SDK_INT >= 29) harness.consentWithAudioDenied() else harness.consent(true)
        assertTrue(first.ready); assertTrue(first.captureId > 0)
        assertEquals(Build.VERSION.SDK_INT, first.sdk)
        assertEquals(1, first.virtualDisplayCreations)
        assertTrue(first.virtualDisplayId >= 0)
        assertTrue("测试需在云端启用无障碍服务；${first.inputDetail}", first.inputAvailable)
        assertTrue(first.inputMappable)
        assertEquals(first.displayWidth, first.captureWidth)
        assertEquals(first.displayHeight, first.captureHeight)
        when (Build.VERSION.SDK_INT) {
            24 -> assertEquals(first.captureWidth.toLong() * 720, first.captureHeight.toLong() * 1280)
            33 -> assertTrue("API33全屏几何应映射", first.inputMappable)
            37 -> assertTrue("API37默认显示尺寸应匹配", first.captureWidth == first.displayWidth && first.captureHeight == first.displayHeight)
        }
        if (Build.VERSION.SDK_INT >= 34) assertTrue("API34+ 应报告有效显示旋转", first.rotationDegrees in listOf(0, 90, 180, 270))
        if (Build.VERSION.SDK_INT < 29) assertFalse("API24 不支持系统播放采集", first.audioCapture)
        else if (!audioRequested) {
            assertFalse("拒绝录音后不应启动系统采集", first.audioCapture)
            assertTrue("拒绝录音后界面应明确显示静音并继续共享", first.appDetail.contains("录音权限未授予"))
        }
        else assertTrue("已授权且选择系统音频后应启动 AudioRecord", first.audioCapture)
        val nonce = UUID.randomUUID().toString()
        val result = harness.streamFor(nonce, 31_000)
        assertEquals("android_media_projection", result.captureSource)
        assertEquals("moonlight_common_c", result.clientDecodeSource)
        assertEquals(nonce, result.nonceSeenOnClient)
        assertTrue(result.renderedDurationMs >= 30_000)
        assertTrue(result.renderedFrameIndices.size >= 3)
        assertTrue(result.renderedFrameIndices.zipWithNext().all { (a,b) -> b > a })
        assertTrue(result.buttonChangedViaGameStream); assertTrue(result.textChangedViaGameStream)
        assertTrue(result.evidenceDirectory.isNotEmpty())
        assertClosed(harness.stop())
        val second = harness.consent(true)
        assertTrue(second.ready); assertNotEquals(first.captureId, second.captureId)
        assertClosed(harness.stop())
    }
    @Test fun realThirtySecondViewOnly() {
        check(Build.VERSION.SDK_INT >= 34) { "仅观看矩阵要求 API34+" }
        val consent = harness.consentViewOnly()
        assertTrue(consent.ready); assertTrue(consent.inputMappable); assertFalse(consent.inputAvailable)
        val nonce = UUID.randomUUID().toString()
        val observed = harness.streamFor(nonce, 31_000)
        assertEquals(nonce, observed.nonceSeenOnClient)
        assertTrue(observed.renderedDurationMs >= 30_000)
        assertFalse(observed.buttonChangedViaGameStream)
        assertFalse(observed.textChangedViaGameStream)
        assertClosed(harness.stop())
    }
    @Test fun consentStopAndRotation() {
        assertTrue(harness.consent(true).ready)
        assertTrue(harness.rotateAndObserveReconsent())
        assertClosed(harness.stop())
    }
    @Test fun frameworkProjectionStopRevokesAndReleasesOwner() {
        val first = harness.consent(true)
        assertTrue(first.ready)
        val stopped = harness.frameworkStopAndAwaitOwnerReleased()
        assertClosed(stopped)
        assertEquals(first.captureId, stopped.captureId)
        val second = harness.consent(true)
        assertTrue(second.ready)
        assertNotEquals(first.captureId, second.captureId)
        assertClosed(harness.stop())
    }
    @Test fun duplicateRouteRejectsWrongTokenAndGeneration() {
        assertTrue(harness.consent(true).ready)
        assertTrue(harness.duplicateRouteAndContextAreRejected())
        assertClosed(harness.stop())
    }
    @Test fun cancelPermissionWaitRejectsOldSession() { assertTrue(harness.cancelPendingPermissionAndCheck()) }
    @Test fun consumedApi34ConsentCannotCreateAnotherDisplay() {
        check(Build.VERSION.SDK_INT >= 34) { "重复 token 用例要求 API34+" }
        assertTrue(harness.consent(true).ready)
        assertTrue(harness.reuseConsumedConsentIsRejected())
        assertClosed(harness.stop())
    }
    @Test fun accessibilityLossAndDisconnectRelease() {
        assertTrue(harness.consent(true).ready)
        assertTrue(harness.disableAccessibilityAndSendInput())
        assertClosed(harness.disconnectAndAwaitClosed())
    }
    @Test fun protectedContentIsReportedFromObservedPixels() {
        assertTrue(harness.consent(true).ready)
        assertTrue(harness.observeProtectedContent())
        assertClosed(harness.stop())
    }
}
