// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.os.IBinder
import io.github.chenming0v0.oreach.android.media.host.CaptureGeometry
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 覆盖系统同时拒绝注入与释放时的完整收尾。 */
class ShizukuLifecycleTest {
    private class RejectingService : IHostInputService {
        val releases = AtomicInteger()
        val destroys = AtomicInteger()
        override fun asBinder(): IBinder? = null
        override fun attachOwner(owner: IBinder?) = ""
        override fun probe() = ""
        override fun captureService(): IBinder? = null
        override fun grantAccessibilityRecovery() = ""
        override fun submitText(media: Long, generation: Long, revision: Long, text: ByteArray) = "系统拒绝粘贴"
        override fun configure(media: Long, generation: Long, revision: Long, width: Int,
                               height: Int, enabled: Boolean) = ""
        override fun submit(media: Long, generation: Long, revision: Long, kind: Int,
                            x: Double, y: Double, action: Int, pointerId: Long, keyCode: Int,
                            modifiers: Int, flags: Int, pressure: Double) = "系统拒绝注入"
        override fun release(media: Long, generation: Long): String {
            releases.incrementAndGet()
            return "系统拒绝释放触点"
        }
        override fun destroy() { destroys.incrementAndGet() }
    }

    @Test fun injectionAndReleaseRejectionMustNotPermanentlyBlockResourceCleanup() {
        val service = RejectingService()
        val failed = CountDownLatch(1)
        val closed = AtomicInteger()
        val endpoint = ShizukuConnection.Endpoint(service, { closed.incrementAndGet() }, { _, _ -> })
        val backend = ShizukuInputBackend(endpoint, { true }, { failed.countDown() })
        val geometry = CaptureGeometry(100, 200, 100, 200, 100, 200, 0, 0)
        assertTrue(backend.activate(11, 22, geometry, true))
        backend.awaitReady()
        assertTrue(backend.enqueue(11, 22, HostInputEvent(6, 0.5, 0.5, 1, pointerId = 7)))
        assertTrue("注入失败必须进入停止回调", failed.await(3, TimeUnit.SECONDS))

        // HostCaptureBridge 只有等这一步正常返回后才会释放 VirtualDisplay、Codec 和 Projection。
        val firstJoin = runCatching { backend.releaseAndJoin() }
        val retryJoin = runCatching { backend.releaseAndJoin() }
        assertEquals(1, service.releases.get())
        assertEquals(1, service.destroys.get())
        assertEquals(1, closed.get())
        assertFalse(backend.enqueue(11, 22, HostInputEvent(4, 0.0, 0.0, 1, keyCode = 65)))
        assertNull("服务已回收后，释放异常不能永久卡住其余资源收尾：${firstJoin.exceptionOrNull()}", firstJoin.exceptionOrNull())
        assertNull("重复 join 应当幂等完成", retryJoin.exceptionOrNull())
    }
}
