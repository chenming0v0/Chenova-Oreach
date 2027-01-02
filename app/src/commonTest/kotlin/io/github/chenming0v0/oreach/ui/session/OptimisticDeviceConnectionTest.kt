// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.DesktopModel
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.DeviceMode
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import kotlin.test.*

class OptimisticDeviceConnectionTest {
    private val target = SavedDevice(TS_PEER, "我的电脑", TAILSCALE_IDENTITY)
    private val connect = UiAction.ConnectDevice(target, UiSessionMode.View)

    private class DelayedEngine : EnginePort {
        val delegate = PreconnectRetryEngine()
        var infoReady = CompletableDeferred(Unit)
        var routesReady = CompletableDeferred(Unit)
        var disconnectReady = CompletableDeferred(Unit)
        var routeFailure: String? = null
        var routeCalls = 0
        override suspend fun request(operation: String, payload: String): String {
            when (operation) {
                "info" -> infoReady.await()
                "disconnect" -> disconnectReady.await()
                "routes" -> {
                    routeCalls++
                    routesReady.await()
                    routeFailure?.let { throw InputFailure(it) }
                }
            }
            return delegate.request(operation, payload)
        }
        override fun shutdown() = Unit
    }

    private inner class Fixture(val scope: TestScope, desktop: Boolean) {
        val engine = DelayedEngine()
        val runtime = UiRuntime(engine, UiTestSecrets(), scope, mediaPlatform = MediaTestPort(), clock = { 1_000_000L })
        val phone = if (desktop) null else PhoneUiState(scope.backgroundScope, runtime)
        val desktop = if (desktop) DesktopModel(scope.backgroundScope, runtime) else null
        private val observers = listOf(
            scope.backgroundScope.launch { runtime.connections.state.collect { runtime.publish() } },
            scope.backgroundScope.launch { runtime.state.collect { apply(it) } },
        )
        fun apply(snapshot: UiSnapshot) { phone?.applySnapshot(snapshot); desktop?.applySnapshot(snapshot) }
        fun tap() { phone?.perform(connect) ?: desktop!!.perform(connect) }
        fun stop() { if (phone != null) phone.closeSession() else desktop!!.endSession() }
        fun assertOpen() {
            if (phone != null) {
                assertEquals(target.trustKey, phone.session?.deviceId)
                assertEquals(DeviceMode.View, phone.session?.mode)
            } else {
                assertTrue(desktop!!.sessionOpen)
                assertEquals(target.trustKey, desktop.session?.deviceId)
                assertEquals(UiSessionMode.View, desktop.session?.mode)
            }
            assertFalse(runtime.state.value.streaming)
            assertFalse(runtime.state.value.inputAllowed)
        }
        fun assertClosed() { assertNull(phone?.session); assertNull(desktop?.session); assertFalse(desktop?.sessionOpen == true) }
        suspend fun ready() {
            runtime.connections.reload(); scope.runCurrent()
            runtime.dispatch(UiAction.InitializeTailscale)
        }
        fun close() { observers.forEach { it.cancel() }; runtime.dispose() }
    }

    @Test fun clickOpensBothShellsBeforeTheEngineRespondsAndCancelClosesImmediately() = runTest {
        for (desktop in listOf(false, true)) {
            val h = Fixture(this, desktop)
            try {
                h.engine.infoReady = CompletableDeferred()
                h.runtime.connections.reload()
                h.tap()
                // 不推进协程调度，点击回调返回时就必须已进入串流页。
                h.assertOpen()
                assertEquals("正在准备连接", h.runtime.state.value.pendingConnectionStatus())
                assertEquals(0, h.engine.routeCalls)
                h.stop()
                h.assertClosed()
                runCurrent()
                h.engine.infoReady.complete(Unit)
                runCurrent()
                h.assertClosed()
                assertNull(h.runtime.state.value.pendingConnection)
                assertTrue(h.engine.delegate.calls.none { it.first == "connect" })
            } finally { h.close() }
        }
    }

    @Test fun routeWaitSurvivesSnapshotRefreshAndRepeatedTapOnlyDialsOnce() = runTest {
        for (desktop in listOf(false, true)) {
            val h = Fixture(this, desktop)
            try {
                h.ready()
                h.engine.routesReady = CompletableDeferred()
                h.tap(); h.assertOpen(); runCurrent()
                assertEquals("正在查询设备线路", h.runtime.state.value.pendingConnectionStatus())
                val pending = h.runtime.state.value.pendingConnection
                h.tap(); runCurrent()
                assertEquals(pending, h.runtime.state.value.pendingConnection)
                h.apply(h.runtime.state.value.copy(nowMillis = 1_000_100L))
                h.assertOpen()
                h.engine.routesReady.complete(Unit); runCurrent()
                h.assertOpen()
                assertEquals(1, h.engine.routeCalls)
                assertEquals(1, h.engine.delegate.calls.count { it.first == "connect" })
                assertTrue(h.runtime.state.value.pendingConnection!!.submitted)
            } finally { h.close() }
        }
    }

    @Test fun routeFailureStaysInsideTheStreamShellUntilReturningToDevices() = runTest {
        for (desktop in listOf(false, true)) {
            val h = Fixture(this, desktop)
            try {
                h.ready()
                h.engine.routeFailure = "authorization_denied"
                h.tap(); runCurrent()
                h.assertOpen()
                assertEquals(noticeForCode("authorization_denied").message, h.runtime.state.value.pendingConnection?.failure)
                assertNull(h.desktop?.pendingRetry(h.runtime.state.value.pendingConnection))
                h.runtime.publish(); h.apply(h.runtime.state.value)
                h.assertOpen()
                h.stop(); h.assertClosed(); runCurrent()
                assertTrue(h.engine.delegate.calls.none { it.first == "connect" })
            } finally { h.close() }
        }
    }

    @Test fun desktopRetryWaitsForDisconnectThenRediscoversOnceInTheOriginalMode() = runTest {
        val h = Fixture(this, true)
        try {
            h.ready()
            h.engine.delegate.connectFailure = "timeout"
            h.tap(); runCurrent()
            val model = requireNotNull(h.desktop)
            val retry = assertNotNull(model.pendingRetry(h.runtime.state.value.pendingConnection))
            h.engine.disconnectReady = CompletableDeferred()
            h.engine.delegate.connectFailure = null
            h.engine.delegate.routeId = "new-route"
            retry(); retry(); runCurrent()
            h.assertOpen()
            assertEquals(LinkPhase.Stopping, h.runtime.state.value.connection.phase)
            assertEquals(1, h.engine.routeCalls)
            h.engine.disconnectReady.complete(Unit); runCurrent()
            h.assertOpen()
            assertEquals(2, h.engine.routeCalls)
            assertTrue(h.runtime.state.value.pendingConnection!!.submitted)
            assertNull(model.pendingRetry(h.runtime.state.value.pendingConnection))
            retry(); runCurrent()
            assertEquals("new-route", h.runtime.state.value.connection.activeRouteId)
            assertEquals(2, h.engine.delegate.calls.count { it.first == "connect" })
            assertEquals(1, h.engine.delegate.calls.count { it.first == "disconnect" })
        } finally { h.close() }
    }

    @Test fun staleDesktopRetryCannotStopOrDialAfterServerIdentityChanges() = runTest {
        val base = multiAccountAssistSnapshot()
        val tablet = base.projectDevices().single { it.platform == "android" && !it.local }.device
        val pending = UiPendingConnection(tablet, UiSessionMode.Control, base.nowMillis,
            submitted = true, failure = "连接超时", failureCode = "timeout")
        val failed = base.copy(pendingConnection = pending,
            connection = base.connection.copy(phase = LinkPhase.Failed, selectedDevice = tablet))
        val actions = object : UiActions {
            override val state = MutableStateFlow(failed)
            override suspend fun dispatch(action: UiAction): UiResult = fail("过期的重试按钮不能发起操作")
        }
        val model = DesktopModel(backgroundScope, actions)
        val retry = assertNotNull(model.pendingRetry(pending))
        val home = base.account.controls.getValue("home")
        actions.state.value = failed.copy(account = base.account.copy(
            controls = base.account.controls + (home.profileId to home.copy(instanceId = "replacement"))))
        assertNull(model.pendingRetry(pending))
        retry()
        actions.state.value = failed.copy(pendingConnection = pending.copy())
        retry()
        runCurrent()
    }

    @Test fun cancellingDesktopRetryDuringCleanupCannotRedialOrReopen() = runTest {
        val h = Fixture(this, true)
        try {
            h.ready()
            h.engine.delegate.connectFailure = "timeout"
            h.tap(); runCurrent()
            val retry = assertNotNull(h.desktop!!.pendingRetry(h.runtime.state.value.pendingConnection))
            h.engine.disconnectReady = CompletableDeferred()
            retry(); runCurrent()
            h.stop(); h.assertClosed()
            h.engine.disconnectReady.complete(Unit); runCurrent()
            retry(); runCurrent()
            h.assertClosed()
            assertEquals(1, h.engine.routeCalls)
            assertEquals(1, h.engine.delegate.calls.count { it.first == "connect" })
        } finally { h.close() }
    }

    @Test fun timeoutReportsFailureWithoutReturningToTheOuterList() = runTest {
        val h = Fixture(this, false)
        try {
            h.engine.infoReady = CompletableDeferred()
            h.runtime.connections.reload()
            h.tap(); h.assertOpen()
            advanceTimeBy(30_001); runCurrent()
            h.assertOpen()
            assertContains(h.runtime.state.value.pendingConnection!!.failure!!, "超时")
        } finally { h.close() }
    }

    @Test fun cancelledRouteQueryCannotReopenThePageOrPreventANewAttempt() = runTest {
        val h = Fixture(this, true)
        try {
            h.ready()
            val oldRoutes = CompletableDeferred<Unit>()
            h.engine.routesReady = oldRoutes
            h.tap(); runCurrent(); h.stop(); h.assertClosed(); runCurrent()
            h.engine.routesReady = CompletableDeferred(Unit)
            h.tap(); h.assertOpen(); runCurrent()
            oldRoutes.complete(Unit); runCurrent()
            h.assertOpen()
            assertEquals(2, h.engine.routeCalls)
            assertEquals(1, h.engine.delegate.calls.count { it.first == "connect" })
        } finally { h.close() }
    }

    @Test fun realAuthorizationTakesOverTheOpenShellBeforeTheFirstFrame() = runTest {
        for (desktop in listOf(false, true)) {
            val h = PreconnectRetryFixture(this, desktop)
            try {
                h.ready()
                if (desktop) h.desktop!!.perform(UiAction.ConnectDevice(h.target, UiSessionMode.Control))
                else h.phone!!.perform(UiAction.ConnectDevice(h.target, UiSessionMode.Control))
                assertNotNull(h.snapshot.pendingConnection)
                assertTrue(if (desktop) h.desktop!!.sessionOpen else h.phone!!.session != null)
                runCurrent(); h.approve()
                assertNull(h.snapshot.pendingConnection)
                assertTrue(h.snapshot.liveClient)
                assertFalse(h.snapshot.streaming)
                assertFalse(h.snapshot.inputAllowed)
                assertTrue(if (desktop) h.desktop!!.sessionOpen else h.phone!!.session != null)
                assertEquals(h.snapshot.media.authorization!!.sessionId,
                    if (desktop) h.desktop!!.session!!.sessionId else h.phone!!.session!!.sessionId)
            } finally { h.close() }
        }
    }

    @Test fun assistanceDoesNotCreateAnOptimisticDeviceSession() = runTest {
        val h = Fixture(this, false)
        try {
            h.ready()
            h.phone!!.perform(UiAction.Assist("missing", "alice", "ABCDEFGHIJ"))
            runCurrent()
            h.assertClosed()
            assertNull(h.runtime.state.value.pendingConnection)
        } finally { h.close() }
    }
}
