// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WindowsMediaAvailabilityTest {
    @Test fun hostCapabilityReasonSurvivesManualModeRoundTrip() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostAvailable = false
        f.backend.hostReason = buildJsonObject {
            put("code", "capture_unavailable"); put("detail", "没有活动显示输出")
        }
        f.port.load()
        assertFalse(f.port.state.value.hostAvailable)
        assertTrue(f.port.state.value.clientAvailable)
        assertEquals("没有活动显示输出", f.port.state.value.hostReason)
        f.port.useManual(true)
        assertEquals("高级手动连接占用媒体入口", f.port.state.value.hostReason)
        f.port.useManual(false)
        assertEquals("没有活动显示输出", f.port.state.value.hostReason)
    }

    @Test fun loadFailureClearsOldCapabilitiesAndRecoversOnReload() = runTest {
        val f = SharedMediaFixture(this)
        f.port.load()
        f.backend.capabilityFailure = "随包媒体资源缺失或不可读取"
        f.port.load()
        assertFalse(f.port.state.value.hostAvailable)
        assertFalse(f.port.state.value.clientAvailable)
        assertTrue(f.port.state.value.hostReason.contains("随包媒体资源缺失或不可读取"))
        f.port.useManual(true); f.port.useManual(false)
        assertFalse(f.port.state.value.hostAvailable)
        f.backend.capabilityFailure = null
        f.port.load()
        assertTrue(f.port.state.value.hostAvailable)
    }

    @Test fun configurationFailureRetainsDiagnosticAndRedactsIdentityMaterial() = runTest {
        val f = SharedMediaFixture(this)
        val port = WindowsMediaPlatformPort(f.backend, SharedSurfaceFactory { _, _, _, _, _ -> error("不应创建画面") },
            backgroundScope, StandardTestDispatcher(testScheduler),
            configurationError = "媒体 DLL 加载失败\n-----BEGIN PRIVATE KEY-----\nsecret-identity")
        port.load()
        assertFalse(port.state.value.hostAvailable)
        assertTrue(port.state.value.hostReason.contains("媒体 DLL 加载失败"))
        assertFalse(port.state.value.hostReason.contains("secret-identity"))
        assertFalse("media.capabilities" in f.calls)
    }
}
