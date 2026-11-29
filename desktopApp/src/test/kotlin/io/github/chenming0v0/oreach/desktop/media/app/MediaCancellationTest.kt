// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import io.github.chenming0v0.oreach.ffi.MediaAuthorizationPhase
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationView
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import kotlin.test.*

/** 只验证控制器并发与失败保留，不作为媒体运行证据。 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MediaCancellationTest {
    @Test fun cancelWaitsForBeginResultAndReclaimsThatExactAuthorization() = runTest {
        val backend = ControlledBackend()
        val controller = MediaSessionController(backend, Path.of("C:/unused/oreach_engine.dll"), backgroundScope)
        controller.begin(PlatformMediaRole.CLIENT, "verified-key", true, "invite", "", "{}")
        runCurrent()
        val close = launch { controller.stop() }
        runCurrent()
        assertFalse(close.isCompleted)
        backend.started.complete(19u)
        close.join()
        assertEquals(listOf("cancel:19", "release:19"), backend.calls)
        assertTrue(controller.canBegin)
    }
    @Test fun failedReleaseKeepsAuthorizationForRetry() = runTest {
        val backend = ControlledBackend()
        val controller = MediaSessionController(backend, Path.of("C:/unused/oreach_engine.dll"), backgroundScope)
        controller.begin(PlatformMediaRole.CLIENT, "verified-key", true, "invite", "", "{}")
        backend.started.complete(23u)
        runCurrent()
        backend.rejectRelease = true
        assertFailsWith<IllegalStateException> { controller.stop() }
        assertTrue(controller.canStop)
        assertFalse(controller.canBegin)
        backend.rejectRelease = false
        controller.stop()
        assertTrue(controller.canBegin)
        assertEquals(2, backend.calls.count { it == "release:23" })
    }
    private class ControlledBackend : MediaBackend {
        val started = CompletableDeferred<ULong>()
        val calls = mutableListOf<String>()
        var rejectRelease = false
        override suspend fun begin(role: PlatformMediaRole, peer: String, confirmed: Boolean, invitation: String?, advertise: String?) = started.await()
        override suspend fun authorization(id: ULong) = MediaAuthorizationView(id, PlatformMediaRole.CLIENT,
            MediaAuthorizationPhase.CONNECTING, null, null, null, 0u, 0u, null)
        override suspend fun cancel(id: ULong) { calls += "cancel:$id" }
        override suspend fun release(id: ULong) { calls += "release:$id"; check(!rejectRelease) { "回收失败" } }
        override suspend fun token(): ULong = error("本测试不登记平台资源")
        override suspend fun request(operation: String, payload: String): String = error("本测试不启动媒体")
        override suspend fun offer(): String = error("本测试不提供offer")
        override suspend fun start(id: ULong, options: String, surface: ULong?): String = error("本测试不提供首帧")
    }
}
