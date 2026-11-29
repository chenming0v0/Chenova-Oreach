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
}
data class HostConsentObservation(val permissionDenied: Boolean, val ready: Boolean, val captureId: Long)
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
data class HostStopObservation(val closed: Boolean, val oldCaptureRejected: Boolean, val oldGenerationInputRejected: Boolean)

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
        check(Build.VERSION.SDK_INT < 34) { "此用例要求 API24–33 输入矩阵；API34+ 请运行真实仅观看用例" }
        val first = harness.consent(true); assertTrue(first.ready); assertTrue(first.captureId > 0)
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
        assertTrue(harness.consent(true).ready)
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
