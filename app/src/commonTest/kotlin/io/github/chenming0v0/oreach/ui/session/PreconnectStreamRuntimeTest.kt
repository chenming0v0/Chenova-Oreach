// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.phoneConnectError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PreconnectStreamRuntimeTest {
    @Test fun realRuntimeSavesThroughS0BeforeAuthorizationWithoutConnectingOrStopping() = runTest {
        val owner = StreamConfigurationOwner()
        val delegate = MediaTestPort()
        val port = object : MediaPlatformPort by delegate {
            override val streamConfigurationPort: StreamConfigurationPort = owner
        }
        val engine = MediaTestEngine()
        val runtime = UiRuntime(engine, Secrets(), this, mediaPlatform = port, clock = { 1_000_000 })
        try {
            backgroundScope.launch { runtime.media.observe() }
            runCurrent()
            val calls = engine.calls.toList()
            assertFalse(runtime.state.value.media.canPresent)
            assertIs<UiResult.Completed>(runtime.dispatch(UiAction.SaveNextStreamConfiguration(StreamPreference(fps = 120))))
            runCurrent()
            assertEquals(120, runtime.media.streamConfigurations.state.value.nextPreference.fps)
            assertEquals(owner.streamConfiguration.value, runtime.media.state.value.streamConfiguration)
            assertIs<UiResult.Completed>(runtime.dispatch(UiAction.SaveNextStreamConfiguration(StreamPreference(revision = 1))))
            runCurrent()
            assertEquals(StreamPreference(revision = 2), owner.streamConfiguration.value.nextPreference)
            assertNull(runtime.media.state.value.authorization)
            assertEquals(calls, engine.calls)
            assertTrue(delegate.starts.isEmpty())
            assertEquals(0, delegate.interrupts); assertEquals(0, delegate.releases)
        } finally { runtime.dispose() }
    }

    @Test fun realRevisionConflictAndAbsentPlatformReturnUnavailableWithoutMediaFailure() = runTest {
        for (present in listOf(false, true)) {
            val owner = StreamConfigurationOwner()
            val delegate = MediaTestPort()
            val port = object : MediaPlatformPort by delegate {
                override val streamConfigurationPort: StreamConfigurationPort? = owner.takeIf { present }
            }
            val engine = MediaTestEngine()
            val runtime = UiRuntime(engine, Secrets(), this, mediaPlatform = port)
            try {
                runCurrent()
                owner.saveNextStart(StreamPreference(fps = 60))
                val result = runtime.dispatch(UiAction.SaveNextStreamConfiguration(StreamPreference(fps = 120)))
                val reason = assertIs<UiResult.Unavailable>(result).reason
                assertEquals(if (present) "配置已更新，请重新选择" else "当前平台尚未接入流配置", reason)
                assertEquals(60, owner.streamConfiguration.value.nextPreference.fps)
                assertNull(runtime.media.state.value.notice)
                assertTrue(engine.calls.isEmpty()); assertTrue(delegate.starts.isEmpty())
                assertEquals(0, delegate.interrupts); assertEquals(0, delegate.releases)
            } finally { runtime.dispose() }
        }
    }

    @Test fun bothModelsKeepAutomaticCodecAfterFirstPlatformRejectionAndReconnect() = runTest {
        for (desktop in listOf(false, true)) {
            val h = PreconnectRetryFixture(this, desktop)
            try {
                h.ready()
                val automatic = StreamPreference()
                assertEquals(automatic, h.config.nextPreference)
                // 首轮不改帧率或格式：协商解析为 H264 后，平台仍可能拒绝启动。
                h.startFailure = "unsupported"
                h.connect(); h.approve(); h.poll()
                val first = h.starts.single()
                assertTrue(h.failed())
                assertEquals("unsupported", h.snapshot.media.notice?.code)
                assertEquals(StreamConfigurationPhase.Closed, h.config.phase)
                assertEquals(automatic.copy(codec = "h264"), h.config.submittedPreference)
                assertEquals(automatic, h.config.nextPreference)
                assertEquals(automatic, h.config.preferenceFor(h.target.trustKey))
                assertEquals(listOf(first), h.interrupts)
                assertEquals(listOf(first), h.releases)

                // 不恢复默认、不重新保存；重连必须继续使用原本的自动偏好。
                h.startFailure = null
                h.reconnect(); h.connect()
                val secondId = assertNotNull(h.snapshot.connection.tailnetSession).sessionId
                assertNotEquals(first.sessionId, secondId)
                assertFalse(h.failed())
                assertEquals(listOf(first), h.starts)
                assertEquals(automatic, h.config.nextPreference)
                h.approve(); h.poll()
                val second = h.starts.last()
                assertEquals(2, h.starts.size)
                assertEquals(secondId, second.sessionId)
                assertTrue(second.generation > first.generation)
                assertFalse(h.failed())
                assertNull(h.snapshot.media.notice)
                assertEquals(MediaPhase.WaitingForFrame, h.snapshot.media.phase)
                assertEquals(StreamConfigurationPhase.Submitted, h.config.phase)
                assertEquals(automatic.copy(codec = "h264"), h.config.submittedPreference)
                assertEquals(automatic, h.config.nextPreference)
                assertEquals(automatic, h.config.preferenceFor(h.target.trustKey))
                assertNull(h.config.confirmed)
                assertFalse(h.snapshot.media.firstFrame)
            } finally { h.close() }
        }
    }

    @Test fun bothModelsRequireSecondApprovalAfterCapabilityRejectionAndDefaultRestore() = runTest {
        for (desktop in listOf(false, true)) {
            val h = PreconnectRetryFixture(this, desktop)
            try {
                h.ready(); h.editor.saveFps(120); runCurrent()
                h.connect()
                assertTrue(h.starts.isEmpty()); assertNull(h.config.attempt)
                val firstId = assertNotNull(h.snapshot.connection.tailnetSession).sessionId
                h.approve(); h.poll()
                val first = h.starts.single()
                assertEquals(firstId, first.sessionId)
                assertTrue(h.failed())
                assertEquals("unsupported", h.snapshot.media.notice?.code)
                assertEquals("cancelled", h.snapshot.connection.notice?.code)
                assertEquals(h.snapshot.media.notice?.message, h.snapshot.phoneConnectError())
                assertEquals(listOf(first), h.interrupts); assertEquals(listOf(first), h.releases)
                val frozen = h.config
                assertEquals(StreamPreference(revision = 1, fps = 120), frozen.submittedPreference)
                assertEquals(StreamConfigurationPhase.Closed, frozen.phase)
                h.editor.restoreDefaults(); runCurrent()
                val reset = StreamPreference(revision = 2)
                val expected = frozen.copy(nextPreference = reset, devicePreferences = mapOf(h.target.trustKey to reset))
                assertEquals(expected, h.config)
                assertTrue(h.failed()); assertEquals("unsupported", h.snapshot.media.notice?.code)
                h.reconnect()
                assertEquals("unsupported", h.snapshot.media.notice?.code)
                h.connect(replayBeforeDispatch = true)
                val secondId = assertNotNull(h.snapshot.connection.tailnetSession).sessionId
                assertNotEquals(firstId, secondId)
                repeat(2) { h.poll() }
                assertFalse(h.failed(), "等待第二次批准时不能锁定旧失败")
                assertNull(h.snapshot.media.notice)
                assertEquals(listOf(first), h.starts)
                assertEquals(expected, h.config)
                assertFailsWith<InputFailure> { h.engine.approve(firstId) }
                h.approve()
                val second = h.starts.last()
                assertEquals(2, h.starts.size); assertEquals(secondId, second.sessionId)
                assertTrue(second.generation > first.generation)
                assertEquals(MediaPhase.WaitingForFrame, h.snapshot.media.phase)
                assertFalse(h.failed(), "新会话等待首帧时不能仍显示旧失败")
                assertEquals(StreamConfigurationPhase.Submitted, h.config.phase)
                assertEquals(StreamPreference(revision = 2, codec = "h264"), h.config.submittedPreference)
                assertEquals(reset, h.config.nextPreference)
                assertEquals(StreamAttemptKey(secondId, second.generation, 2, h.snapshot.media.target), h.config.attempt)
                assertNull(h.config.confirmed); assertFalse(h.snapshot.media.firstFrame)
                assertEquals(0uL, h.snapshot.media.framesPresented); assertEquals(0uL, h.snapshot.media.audioFramesPlayed)
                assertFalse(h.snapshot.streaming)
                h.cancel()
                assertFalse(h.snapshot.media.retainsResources)
                assertEquals(StreamConfigurationPhase.Closed, h.config.phase)
                assertEquals(listOf(first, second), h.interrupts); assertEquals(listOf(first, second), h.releases)
                assertEquals(2, h.engine.calls.count { it.first == "connect" })
            } finally { h.close() }
        }
    }

    @Test fun secondAttemptStartFailureAndOrdinaryConnectionFailureRemainVisible() = runTest {
        for (desktop in listOf(false, true)) for (mediaFailure in listOf(false, true)) {
            val h = PreconnectRetryFixture(this, desktop)
            try {
                h.rejectFirstAndReselect()
                h.editor.restoreDefaults(); runCurrent()
                if (mediaFailure) h.startFailure = "timeout" else h.engine.connectFailure = "permission_denied"
                h.connectResultGate = CompletableDeferred()
                h.connect()
                if (mediaFailure) { assertFalse(h.failed()); h.approve(); h.poll() }
                assertTrue(h.failed())
                // 本次失败先到模型，随后交付 Connect 结果仍须保留该失败。
                h.connectResultGate!!.complete(Unit); runCurrent()
                assertTrue(h.failed())
                if (mediaFailure) {
                    assertEquals("timeout", h.snapshot.media.notice?.code)
                    assertEquals(h.snapshot.media.notice?.message, h.snapshot.phoneConnectError())
                    assertEquals(StreamPreference(revision = 2, codec = "h264"), h.config.submittedPreference)
                    assertEquals(StreamPreference(revision = 2), h.config.nextPreference)
                    assertEquals(2, h.releases.size)
                } else {
                    assertNull(h.snapshot.media.notice)
                    assertEquals("permission_denied", h.snapshot.connection.notice?.code)
                    assertEquals(h.snapshot.connection.notice?.message, h.snapshot.phoneConnectError())
                    assertEquals(1, h.starts.size)
                }
            } finally { h.close() }
        }
    }

    @Test fun invalidExplicitConnectAndBusyReleaseKeepPreviousFailureAndFrozenAttempt() = runTest {
        val h = PreconnectRetryFixture(this, false)
        try {
            h.rejectFirstAndReselect()
            val frozen = h.config
            val notice = h.snapshot.media.notice
            val valid = UiAction.Connect(h.target, h.engine.routeId, UiSessionMode.Control, true)
            for (invalid in listOf(valid.copy(userConfirmed = false), valid.copy(routeId = "expired-route"),
                valid.copy(device = h.target.copy(id = "changed-peer")), valid.copy(device = h.target.copy(profileId = "other")))) {
                assertIs<UiResult.Unavailable>(h.runtime.dispatch(invalid))
                assertEquals(notice, h.runtime.media.state.value.notice)
                assertEquals(frozen, h.config)
            }
            h.now = 1_030_001
            assertIs<UiResult.Unavailable>(h.runtime.dispatch(valid))
            h.now = 1_000_000
            h.delegate.state.value = h.delegate.state.value.copy(clientAvailable = false)
            assertIs<UiResult.Unavailable>(h.runtime.dispatch(valid))
            h.delegate.state.value = h.delegate.state.value.copy(clientAvailable = true); runCurrent()
            assertEquals(notice, h.runtime.media.state.value.notice)
            assertEquals(1, h.engine.calls.count { it.first == "connect" })
            h.releaseBusy = true
            h.connect(); h.approve()
            assertTrue(h.snapshot.media.retainsResources); assertFalse(h.snapshot.media.stopBusy)
            assertEquals("unsupported", h.snapshot.media.notice?.code)
            val retained = h.config
            assertIs<UiResult.Unavailable>(h.runtime.dispatch(valid))
            assertEquals("unsupported", h.runtime.media.state.value.notice?.code)
            assertEquals(retained, h.config)
            h.releaseBusy = false
            h.runtime.dispatch(UiAction.Stop); runCurrent()
            assertFalse(h.snapshot.media.retainsResources)
            assertEquals(2, h.releases.size)
        } finally { h.close() }
    }

    @Test fun diagnosticAndDirectRoutesCannotClearReleasedMediaFailure() = runTest {
        val h = PreconnectRetryFixture(this, false)
        try {
            h.rejectFirstAndReselect()
            val frozen = h.config
            val notice = h.snapshot.media.notice
            h.engine.routeGrant = "transport_socket"
            h.runtime.connections.discoverRoutes(TS_PEER, purpose = SessionPurpose.Diagnostic); runCurrent()
            assertIs<UiResult.Unavailable>(h.runtime.dispatch(UiAction.Connect(h.target, h.engine.routeId, UiSessionMode.Control, true)))
            assertEquals(notice, h.runtime.media.state.value.notice)
            h.engine.routeSource = "direct"; h.engine.routeGrant = "media_session"
            val direct = h.target.copy(profileId = null)
            h.runtime.connections.selectDevice(direct)
            h.runtime.connections.discoverRoutes(TS_PEER, purpose = SessionPurpose.RemoteControl); runCurrent()
            assertIs<UiResult.Unavailable>(h.runtime.dispatch(UiAction.Connect(direct, h.engine.routeId, UiSessionMode.Control, true)))
            assertEquals(notice, h.runtime.media.state.value.notice)
            assertEquals(frozen, h.config)
            assertEquals(1, h.engine.calls.count { it.first == "connect" })
        } finally { h.close() }
    }

    @Test fun cancellingSecondPendingRequestCannotBeginOrAcceptLateApproval() = runTest {
        for (desktop in listOf(false, true)) {
            val h = PreconnectRetryFixture(this, desktop)
            try {
                h.rejectFirstAndReselect(); h.editor.restoreDefaults(); runCurrent()
                val frozen = h.config
                h.connect()
                val id = assertNotNull(h.snapshot.connection.tailnetSession).sessionId
                assertFalse(h.failed())
                h.cancel()
                assertEquals("cancelled", h.engine.sessions.getValue(id).text("state"))
                assertFailsWith<InputFailure> { h.engine.approve(id) }
                h.poll()
                assertFalse(h.snapshot.media.retainsResources)
                assertEquals(1, h.starts.size); assertEquals(1, h.releases.size)
                assertEquals(frozen, h.config)
            } finally { h.close() }
        }
    }

    private class Secrets : SecretStore {
        private val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
}
