// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.scan

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 在 Android 主线程复现 owner 与异步结果顺序；驱动真实性由相机测试另行验收。 */
@RunWith(AndroidJUnit4::class)
class AndroidScanToolsTest {
    private class Camera : ScanCameraControl {
        var running = false
        var toggles = 0
        override fun resume() { running = true }
        override fun pause() { running = false }
        override fun toggleTorch() { toggles++ }
    }
    private class Harness : AutoCloseable {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val reply = CompletableDeferred<ScanImageResult>()
        val finished = CompletableDeferred<Unit>()
        var reads = 0
        var launches = 0
        var ignoreCancellation = false
        val results = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val camera = Camera()
        val tools = AndroidScanTools(scope) {
            reads++
            val result = if (ignoreCancellation) withContext(NonCancellable) { reply.await() } else reply.await()
            finished.complete(Unit)
            result
        }
        val session = ScanSession({ results += it }, { errors += it })
        init { main {
            tools.launchPicker = { launches++ }
            tools.foreground(true)
            tools.attach(session)
            tools.camera(session, camera)
        } }
        fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
        fun selected() = tools.imageSelected(Uri.parse("content://scan.fixture/selected"))
        fun finish(result: ScanImageResult) {
            main { reply.complete(result) }
            runBlocking { withTimeout(5_000) { finished.await() } }
            instrumentation.waitForIdleSync()
        }
        override fun close() { main { tools.close(); scope.cancel() } }
    }

    @Test fun photoPausesCameraAndValidResultWaitsForConfirmation() = Harness().use { h ->
        h.main {
            h.tools.torchState(h.session, true)
            h.tools.pickImage()
            assertFalse(h.camera.running)
            assertFalse(h.tools.torchOn)
            h.selected()
        }
        h.finish(ScanImageResult.Found(ScanTestFixtures.server))
        h.main {
            assertEquals(1, h.results.size)
            assertTrue(h.session.awaitingConfirmation)
            assertFalse(h.camera.running)
            h.tools.cameraResult(h.session, "late camera result")
            assertEquals(1, h.results.size)
        }
    }

    @Test fun cancellationWaitsForForegroundBeforeResuming() = Harness().use { h -> h.main {
        h.tools.pickImage(); h.tools.foreground(false)
        h.tools.imageSelected(null)
        assertTrue(h.errors.isEmpty())
        assertFalse(h.camera.running)
        h.tools.foreground(true)
        assertTrue(h.camera.running)
        assertEquals(listOf("已取消选择图片"), h.errors)
        assertTrue(h.results.isEmpty())
    } }

    @Test fun oldPickerResultCannotReadIntoNewPage() = Harness().use { h -> h.main {
        h.tools.pickImage()
        h.tools.detach(h.session)
        val next = ScanSession({ error("旧结果污染新页面") }, {})
        h.tools.attach(next)
        h.tools.pickImage()
        assertEquals(1, h.launches)
        h.selected()
        assertEquals(0, h.reads)
        h.tools.pickImage()
        assertEquals(2, h.launches)
        h.tools.detach(h.session)
        h.tools.imageSelected(null)
    } }

    @Test fun lateNonCancellableDecodeCannotReachReplacement() = Harness().use { h ->
        h.main {
            h.ignoreCancellation = true
            h.tools.pickImage(); h.selected()
            h.tools.detach(h.session)
            h.tools.attach(ScanSession({ error("旧解码污染新页面") }, {}))
        }
        h.finish(ScanImageResult.Found(ScanTestFixtures.server))
        h.main { assertTrue(h.results.isEmpty()) }
    }

    @Test fun backgroundDecodeDeliversOnlyOnSamePageResume() = Harness().use { h ->
        h.main { h.tools.pickImage(); h.selected(); h.tools.foreground(false) }
        h.finish(ScanImageResult.Found(ScanTestFixtures.server))
        h.main {
            assertTrue(h.results.isEmpty())
            assertFalse(h.camera.running)
            h.tools.foreground(true)
            assertEquals(1, h.results.size)
            assertFalse(h.camera.running)
        }
    }

    @Test fun invalidQrUsesOriginalCallbackAndCameraContinues() = Harness().use { h ->
        h.main { h.tools.pickImage(); h.selected() }
        h.finish(ScanImageResult.Found("not a server"))
        h.main {
            assertEquals(listOf("not a server"), h.results)
            assertFalse(h.session.awaitingConfirmation)
            assertTrue(h.camera.running)
        }
    }

    @Test fun missingCameraDoesNotPreventPhotoSelectionAndLaunchIsSingle() = Harness().use { h -> h.main {
        h.tools.camera(h.session, null)
        h.tools.toggleTorch()
        assertTrue(h.errors.single().contains("相机权限"))
        h.tools.pickImage(); h.tools.pickImage()
        assertEquals(1, h.launches)
        h.tools.imageSelected(null)
        assertTrue(h.results.isEmpty())
    } }

    @Test fun oldTorchAndErrorCallbacksCannotChangeNewOwner() = Harness().use { h -> h.main {
        val next = ScanSession({}, { error("旧错误污染新页面") })
        h.tools.attach(next)
        h.tools.torchState(h.session, true)
        h.tools.cameraError(h.session, "旧错误")
        assertFalse(h.tools.torchOn)
        assertTrue(h.errors.isEmpty())
    } }

    @Test fun pickerLaunchFailureRestoresCurrentCamera() = Harness().use { h -> h.main {
        h.tools.launchPicker = { throw android.content.ActivityNotFoundException() }
        h.tools.pickImage()
        assertTrue(h.camera.running)
        assertTrue(h.errors.single().contains("系统图片选择器"))
        assertTrue(h.results.isEmpty())
    } }

    @Test fun decodeFailureReturnsNoticeAndRestoresCamera() = Harness().use { h ->
        h.main { h.tools.pickImage(); h.selected() }
        h.finish(ScanImageResult.Failure("未在图片中识别到二维码"))
        h.main {
            assertTrue(h.camera.running)
            assertTrue(h.results.isEmpty())
            assertEquals(listOf("未在图片中识别到二维码"), h.errors)
        }
    }
}
