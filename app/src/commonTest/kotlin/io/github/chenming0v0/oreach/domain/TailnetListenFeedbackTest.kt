// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class TailnetListenFeedbackTest {
    @Test fun tailscaleOnlyWaitsForListenerWithoutOfficialLoginOrDirectUdp() = runTest {
        val f = Fixture(this)
        try {
            f.ready()
            assertTrue(f.runtime.state.value.account.identities.all { it.source == IdentitySource.Tailscale })
            assertTrue(f.runtime.state.value.account.controls.isEmpty())
            f.engine.listenWait = CompletableDeferred()
            val pending = async { f.runtime.dispatch(UiAction.ListenTailnet(true)) }
            runCurrent()
            assertFalse(pending.isCompleted)
            assertFalse(f.runtime.state.value.tailnetApproval.listening)
            f.engine.listenWait!!.complete(Unit)
            assertEquals(UiResult.Completed("已开启 Tailscale 远程协助监听"), pending.await())
            assertTrue(f.runtime.state.value.tailnetApproval.listening)
            assertFalse(f.engine.calls.any { it.first in listOf("backend", "control_plane") })
        } finally { f.runtime.dispose() }
    }

    @Test fun unavailableHostReportsPlatformReasonAndPollingKeepsItUntilRetry() = runTest {
        val f = Fixture(this)
        try {
            f.ready()
            val reason = "随包 Sunshine 或 assets 缺失"
            f.port.state.value = MediaPlatformState(clientAvailable = true, hostReason = reason)
            val result = assertIs<UiResult.Unavailable>(f.runtime.dispatch(UiAction.ListenTailnet(true)))
            assertEquals(reason, result.reason)
            assertEquals("unsupported", f.runtime.state.value.tailnetApproval.notice?.code)
            assertFalse(f.engine.calls.any { it.second.text("op") == "listen" })
            advanceTimeBy(2_001); runCurrent()
            assertEquals(reason, f.runtime.state.value.tailnetApproval.notice?.message)
            f.engine.listFailure = "timeout"
            f.runtime.tailnetApprovals.refresh(); runCurrent()
            assertEquals("timeout", f.runtime.state.value.tailnetApproval.notice?.code)
            f.engine.listFailure = null
            f.runtime.tailnetApprovals.refresh(); runCurrent()
            assertEquals(reason, f.runtime.state.value.tailnetApproval.notice?.message)
            f.port.state.value = MediaPlatformState(clientAvailable = true, hostAvailable = true)
            assertIs<UiResult.Completed>(f.runtime.dispatch(UiAction.ListenTailnet(true)))
            assertNull(f.runtime.state.value.tailnetApproval.notice)
        } finally { f.runtime.dispose() }
    }

    @Test fun recoveredInboxClearsItsOwnTransientError() = runTest {
        val f = Fixture(this)
        try {
            f.ready(); f.engine.listFailure = "timeout"
            f.runtime.tailnetApprovals.refresh(); runCurrent()
            assertEquals("timeout", f.runtime.state.value.tailnetApproval.notice?.code)
            f.engine.listFailure = null
            f.runtime.tailnetApprovals.refresh(); runCurrent()
            assertNull(f.runtime.state.value.tailnetApproval.notice)
        } finally { f.runtime.dispose() }
    }

    @Test fun newApprovalClearsPreviousDecisionErrorAcrossPolling() = runTest {
        val h = tailnetHarness()
        val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.listen(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView(role = "host")
        inbox.refresh(); runCurrent()
        val current = inbox.state.value.sessions.single()
        inbox.reject(current.copy(revision = requireNotNull(current.revision) + 1u)); runCurrent()
        assertEquals("stale_generation", inbox.state.value.notice?.code)
        inbox.approve(current); runCurrent()
        assertNull(inbox.state.value.notice)
        inbox.refresh(); runCurrent()
        assertNull(inbox.state.value.notice)
        assertEquals("accepted", h.links.state.value.tailnetSession?.state)
    }

    @Test fun nativeListenFailureIsReturnedInsteadOfRequestSubmitted() = runTest {
        val f = Fixture(this)
        try {
            f.ready(); f.engine.listenFailure = "port_in_use"
            val result = assertIs<UiResult.Unavailable>(f.runtime.dispatch(UiAction.ListenTailnet(true)))
            assertEquals(noticeForCode("port_in_use").message, result.reason)
            assertFalse(f.runtime.state.value.tailnetApproval.listening)
        } finally { f.runtime.dispose() }
    }

    @Test fun stopFailureRemainsRetryableAndCannotReenableListener() = runTest {
        val f = Fixture(this)
        try {
            f.ready()
            assertIs<UiResult.Completed>(f.runtime.dispatch(UiAction.ListenTailnet(true)))
            f.engine.stopBusy = true
            assertIs<UiResult.Unavailable>(f.runtime.dispatch(UiAction.ListenTailnet(false)))
            assertTrue(f.runtime.state.value.tailnetApproval.stopping)
            val retry = assertIs<UiResult.Unavailable>(f.runtime.dispatch(UiAction.ListenTailnet(true)))
            assertTrue(retry.reason.contains("重试停止"))
            assertEquals(1, f.engine.calls.count { it.second.text("op") == "listen" })
            f.engine.stopBusy = false
            assertEquals(UiResult.Completed("已停止 Tailscale 远程协助监听"), f.runtime.dispatch(UiAction.ListenTailnet(false)))
            assertFalse(f.runtime.state.value.tailnetApproval.listening)
            assertFalse(f.runtime.state.value.tailnetApproval.stopping)
        } finally { f.runtime.dispose() }
    }

    @Test fun logoutDuringListenCannotReportSuccessOrRestoreListener() = runTest {
        val f = Fixture(this)
        try {
            f.ready(); f.engine.listenWait = CompletableDeferred()
            val pending = async { f.runtime.dispatch(UiAction.ListenTailnet(true)) }
            runCurrent()
            f.runtime.tailnetApprovals.updateTailscale(TailscaleState())
            assertIs<UiResult.Unavailable>(pending.await())
            f.engine.listenWait!!.complete(Unit); runCurrent()
            assertFalse(f.runtime.state.value.tailnetApproval.listening)
        } finally { f.runtime.dispose() }
    }

    @Test fun readinessExplainsEngineConnectionAndResourceStateWithoutPermissionErrors() {
        val ready = ConnectionState(info = readInfo(parseObject(CONTROL_INFO)), phase = LinkPhase.Idle)
        val platform = MediaPlatformState(hostAvailable = true)
        fun blocked(state: ConnectionState, resources: Boolean = false) =
            requireNotNull(state.tailnetHostNotice(true, platform, resources))
        assertEquals("unauthorized", ready.tailnetHostNotice(false, platform, false)?.code)
        assertEquals("invalid_state", blocked(ConnectionState()).code)
        assertTrue(blocked(ready.copy(phase = LinkPhase.Failed)).message.contains("连接状态异常"))
        assertTrue(blocked(ready.copy(busy = true)).message.contains("停止连接"))
        assertTrue(blocked(ready.copy(routesBusy = true)).message.contains("查询"))
        assertTrue(blocked(ready, resources = true).message.contains("回收"))
        assertNull(ready.tailnetHostNotice(true, platform, false))
    }

    private class Fixture(private val scope: TestScope) {
        val engine = TailnetTestEngine().apply {
            info = CONTROL_INFO.replace("\"direct_udp\":true", "\"direct_udp\":false,\"tailscale\":true")
        }
        val port = MediaTestPort()
        val runtime = UiRuntime(engine, UiTestSecrets(), scope, mediaPlatform = port, clock = { 1_000_000 })
        fun ready() {
            runtime.start(); scope.runCurrent()
            assertTrue(runtime.state.value.tailscale.loggedIn)
            assertTrue(runtime.connections.canApproveTailnet())
        }
    }
}
