// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.os.IBinder
import io.github.chenming0v0.oreach.android.media.host.CaptureGeometry
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ShizukuInputBackendTest {
    private class Service : IHostInputService {
        data class Input(val revision: Long, val kind: Int, val action: Int, val x: Double, val y: Double, val key: Int)
        val inputs = Collections.synchronizedList(mutableListOf<Input>())
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        var submitted = CountDownLatch(0)
        var blockNext = false
        var error = ""
        var onDestroy: () -> Unit = {}
        @Volatile var released = false
        @Volatile var destroyed = false
        override fun asBinder(): IBinder? = null
        override fun attachOwner(owner: IBinder?) = ""
        override fun probe() = ""
        override fun grantAccessibilityRecovery() = ""
        override fun configure(media: Long, generation: Long, revision: Long, width: Int, height: Int, enabled: Boolean) = ""
        override fun submit(media: Long, generation: Long, revision: Long, kind: Int, x: Double, y: Double,
                            action: Int, pointerId: Long, keyCode: Int, modifiers: Int, flags: Int, pressure: Double): String {
            if (blockNext) {
                blockNext = false; entered.countDown()
                check(unblock.await(3, TimeUnit.SECONDS))
            }
            inputs.add(Input(revision, kind, action, x, y, keyCode))
            submitted.countDown()
            return error
        }
        override fun release(media: Long, generation: Long): String { released = true; return "" }
        override fun destroy() { onDestroy(); destroyed = true }
    }
    private val geometry = CaptureGeometry(200, 200, 100, 200, 100, 200, 0, 0)
    private fun backend(service: Service, authorized: () -> Boolean = { true }, failed: (String) -> Unit = {}) =
        ShizukuInputBackend(ShizukuConnection.Endpoint(service, {}, { _, _ -> }), authorized, failed).also {
            assertTrue(it.activate(11, 22, geometry, true)); it.awaitReady()
        }
    private fun key(code: Int, down: Boolean = true) = HostInputEvent(4, 0.0, 0.0, if (down) 1 else 0, keyCode = code)

    @Test fun rejectsStaleMediaGenerationAndRevokedAuthorization() {
        val service = Service()
        var authorized = true
        val input = backend(service, { authorized })
        try {
            assertFalse(input.enqueue(10, 22, key(65)))
            assertFalse(input.enqueue(11, 21, key(65)))
            authorized = false
            assertFalse(input.enqueue(11, 22, key(65)))
        } finally { input.releaseAndJoin() }
        assertTrue(service.inputs.isEmpty())
        assertTrue(service.released && service.destroyed)
    }

    @Test fun geometryChangeDiscardsQueuedOldInputAndAcceptsNewRevision() {
        val service = Service().apply { blockNext = true; submitted = CountDownLatch(2) }
        val input = backend(service)
        try {
            input.enqueue(11, 22, key(65))
            assertTrue(service.entered.await(3, TimeUnit.SECONDS))
            input.enqueue(11, 22, key(66))
            input.updateGeometry(11, 22, geometry.copy(revision = 2), true)
            input.enqueue(11, 22, key(67))
            service.unblock.countDown()
            assertTrue(service.submitted.await(3, TimeUnit.SECONDS))
            input.pauseAndJoin()
        } finally { service.unblock.countDown(); input.releaseAndJoin() }
        assertEquals(listOf(65, 67), service.inputs.map { it.key })
        assertTrue(service.inputs.first().revision < service.inputs.last().revision)
    }

    @Test fun continuousMovesCoalesceWithoutDroppingButtonBoundaries() {
        val service = Service().apply { blockNext = true; submitted = CountDownLatch(5) }
        val input = backend(service)
        try {
            input.enqueue(11, 22, key(65))
            assertTrue(service.entered.await(3, TimeUnit.SECONDS))
            repeat(100) { input.enqueue(11, 22, HostInputEvent(1, 0.5, it / 200.0, 0)) }
            input.enqueue(11, 22, HostInputEvent(2, 0.0, 0.0, 1, keyCode = 1))
            input.enqueue(11, 22, HostInputEvent(1, 0.5, 0.75, 0))
            input.enqueue(11, 22, HostInputEvent(2, 0.0, 0.0, 0, keyCode = 1))
            service.unblock.countDown()
            assertTrue(service.submitted.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(4, 1, 2, 1, 2), service.inputs.map { it.kind })
            assertEquals(listOf(1, 0), service.inputs.filter { it.kind == 2 }.map { it.action })
        } finally { service.unblock.countDown(); input.releaseAndJoin() }
    }

    @Test fun letterboxClickIsIgnoredAndOffContentTouchUpStillReachesService() {
        val service = Service().apply { submitted = CountDownLatch(2) }
        val input = backend(service)
        try {
            input.enqueue(11, 22, HostInputEvent(1, 0.1, 0.5, 0))
            input.enqueue(11, 22, HostInputEvent(2, 0.0, 0.0, 1, keyCode = 1))
            input.enqueue(11, 22, HostInputEvent(6, 0.5, 0.5, 1, pointerId = 7))
            input.enqueue(11, 22, HostInputEvent(6, 0.1, 0.5, 2, pointerId = 7))
            assertTrue(service.submitted.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(6, 6), service.inputs.map { it.kind })
            assertEquals(-1.0, service.inputs.last().x, 0.0)
        } finally { input.releaseAndJoin() }
    }

    @Test fun pauseCanResumeSameSessionButReleaseCannot() {
        val service = Service()
        val input = backend(service)
        input.pauseAndJoin()
        assertTrue(input.enqueue(11, 22, key(65)))
        assertTrue(input.updateGeometry(11, 22, geometry.copy(revision = 1), true))
        input.awaitReady()
        input.releaseAndJoin()
        assertFalse(input.enqueue(11, 22, key(65)))
        assertFalse(input.updateGeometry(11, 22, geometry.copy(revision = 2), true))
        assertTrue(service.inputs.isEmpty())
    }

    @Test fun expectedServiceDeathIsMarkedBeforeDestroyCallback() {
        val service = Service()
        val endpoint = ShizukuConnection.Endpoint(service, {}, { _, _ -> })
        val input = ShizukuInputBackend(endpoint, { true }, { fail(it) })
        input.activate(11, 22, geometry, true)
        input.awaitReady()
        var expectedDeath = false
        service.onDestroy = { expectedDeath = endpoint.retiring }
        input.releaseAndJoin()
        assertTrue("服务同步死亡时必须已经处于主动关闭状态", expectedDeath)
    }

    @Test fun injectionFailureStopsSessionAndReleasesService() {
        val service = Service().apply { error = "系统拒绝注入" }
        val failure = CountDownLatch(1)
        val input = backend(service, failed = { failure.countDown() })
        input.enqueue(11, 22, key(65))
        assertTrue(failure.await(3, TimeUnit.SECONDS))
        input.releaseAndJoin()
        assertFalse(input.enqueue(11, 22, key(66)))
        assertTrue(service.released && service.destroyed)
    }
}
