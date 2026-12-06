// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.ConnectModal
import io.github.chenming0v0.oreach.ui.desktop.ConnectTarget
import io.github.chenming0v0.oreach.ui.desktop.DesktopModel
import io.github.chenming0v0.oreach.ui.desktop.preconnectStreamConfiguration
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.DeviceMode
import io.github.chenming0v0.oreach.ui.phone.PhoneModal
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import io.github.chenming0v0.oreach.ui.phone.preconnectStreamConfiguration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.*
import kotlin.test.*

/** 只替代引擎和平台边界；模型、动作、连接/媒体 store 与配置 owner 均走正式实现。 */
internal class PreconnectRetryFixture(private val scope: TestScope, desktop: Boolean) {
    val engine = PreconnectRetryEngine()
    val owner = StreamConfigurationOwner()
    val delegate = MediaTestPort()
    val starts = mutableListOf<MediaAuthorization>()
    val interrupts = mutableListOf<MediaAuthorization>()
    val releases = mutableListOf<MediaAuthorization>()
    var releaseBusy = false
    var startFailure: String? = null
    private val port = object : MediaPlatformPort by delegate {
        override val streamConfigurationPort: StreamConfigurationPort = owner
        override suspend fun start(authorization: MediaAuthorization): String {
            starts += authorization
            val attempt = owner.begin(authorization)
            val capability = preconnectTestCapability(30)
            val selected = checkNotNull(owner.selectForStart(attempt.key, capability))
            StreamConfigurationPolicy.validateForStart(selected, capability)?.let { reason ->
                check(owner.failed(attempt.key, reason))
                throw InputFailure("unsupported")
            }
            startFailure?.let { code ->
                check(owner.failed(attempt.key, code))
                throw InputFailure(code)
            }
            engine.active = authorization
            check(owner.submitted(attempt.key, MediaTarget(7u, authorization.generation)))
            return engine.accepted()
        }
        override suspend fun interrupt(authorization: MediaAuthorization) { interrupts += authorization }
        override suspend fun release(authorization: MediaAuthorization) {
            if (releaseBusy) throw InputFailure("busy")
            check(authorization in interrupts)
            check(engine.sessions.getValue(authorization.sessionId).text("state") == "cancelled")
            check(owner.closed(requireNotNull(owner.streamConfiguration.value.attempt)))
            releases += authorization
        }
    }
    var now = 1_000_000L
    val runtime = UiRuntime(engine, UiTestSecrets(), scope, mediaPlatform = port, clock = { now })
    var connectResultGate: CompletableDeferred<Unit>? = null
    private val actions = object : UiActions {
        override val state = runtime.state
        override suspend fun dispatch(action: UiAction): UiResult {
            val result = runtime.dispatch(action)
            // 只延迟结果交付，让真实新会话失败先到模型；不改变动作、批准或媒体状态。
            if (action is UiAction.Connect) connectResultGate?.await()
            return result
        }
    }
    val target = SavedDevice(TS_PEER, "测试伙伴", TAILSCALE_IDENTITY)
    val phone = if (desktop) null else PhoneUiState(scope.backgroundScope, actions)
    val desktop = if (desktop) DesktopModel(scope.backgroundScope, actions) else null
    val editor = phone?.preconnectStreamConfiguration(target, inspectCurrentAttempt = true)
        ?: requireNotNull(this.desktop).preconnectStreamConfiguration(target, inspectCurrentAttempt = true)
    val config get() = owner.streamConfiguration.value
    val snapshot get() = runtime.state.value
    private val observers = listOf(
        scope.backgroundScope.launch { runtime.media.observe() },
        scope.backgroundScope.launch { runtime.media.state.collect { runtime.publish() } },
        scope.backgroundScope.launch { runtime.connections.state.collect { runtime.publish() } },
        scope.backgroundScope.launch { runtime.state.collect { phone?.applySnapshot(it); this@PreconnectRetryFixture.desktop?.applySnapshot(it) } },
    )

    suspend fun ready() {
        runtime.connections.reload(); scope.runCurrent()
        assertIs<UiResult.Completed>(runtime.dispatch(UiAction.InitializeTailscale))
        discover()
    }
    suspend fun discover() {
        assertIs<UiResult.Accepted>(runtime.dispatch(UiAction.Discover(target)))
        scope.runCurrent()
        assertTrue(snapshot.connection.canStart)
    }
    fun connect(replayBeforeDispatch: Boolean = false) {
        val previous = snapshot
        if (phone != null) phone.startConnect(target.name, target.trustKey, mode = DeviceMode.Control,
            line = phone.lines().first { it.ok && it.targetDeviceId == target.id })
        else requireNotNull(desktop).startConnect(ConnectTarget(target.name, target.trustKey),
            desktop.lines().first { it.ok && it.targetDeviceId == target.id }, "control")
        if (replayBeforeDispatch) {
            // 对应正式根在 Connect 协程执行前的 SideEffect 重投，不能绕过真实模型。
            phone?.applySnapshot(previous); desktop?.applySnapshot(previous)
            assertTrue(failed())
        }
        scope.runCurrent()
    }
    fun approve() {
        engine.approve(requireNotNull(snapshot.connection.tailnetSession).sessionId)
        poll()
    }
    fun poll() { runtime.connections.reload(); scope.runCurrent() }
    fun reconnect() {
        if (phone != null) phone.failSwitch(target.trustKey, DeviceMode.Control)
        else requireNotNull(desktop).reconnect(desktop.modals.filterIsInstance<ConnectModal>().last())
        scope.runCurrent()
        assertTrue(snapshot.connection.canStart)
    }
    fun failed(): Boolean = phone?.modals?.filterIsInstance<PhoneModal.Connect>()?.lastOrNull()?.fail
        ?: requireNotNull(desktop).modals.filterIsInstance<ConnectModal>().last().fail
    fun cancel() {
        if (phone != null) phone.pop() else requireNotNull(desktop).closeModal()
        scope.runCurrent()
    }
    suspend fun rejectFirstAndReselect() {
        ready(); editor.saveFps(120); scope.runCurrent()
        connect(); approve(); poll()
        assertFalse(snapshot.media.retainsResources)
        assertEquals("unsupported", snapshot.media.notice?.code)
        reconnect()
    }
    fun close() { observers.forEach { it.cancel() }; runtime.dispose() }
}

/** 显式批准才推进授权；保留每次 session/generation，并且从不制造首帧。 */
internal class PreconnectRetryEngine : EnginePort {
    val calls = mutableListOf<Pair<String, JsonObject>>()
    val sessions = linkedMapOf<String, JsonObject>()
    var routeId = "retry-route"
    var routeSource = "tailscale"
    var routeGrant = "media_session"
    var active: MediaAuthorization? = null
    var mediaPhase = "waiting_for_frame"
    var connectFailure: String? = null
    private var serial = 0

    fun approve(id: String) {
        val before = sessions.getValue(id)
        if (before.text("state") != "pending") throw InputFailure("stale_generation")
        sessions[id] = successor(before, "active")
    }
    private fun successor(before: JsonObject, state: String) = tsView(state, session = before.requiredText("session_id"),
        route = before.requiredText("route_id"), revision = before.mediaNumber("revision") + 1u).tsEdit(
        "generation" to before.getValue("generation"))
    fun accepted() = parseObject(MEDIA_ACCEPTED).tsEdit("generation" to JsonPrimitive(requireNotNull(active).generation)).toString()
    override suspend fun request(operation: String, payload: String): String {
        val request = parseObject(payload); calls += operation to request
        return when (operation) {
            "info" -> CONTROL_INFO
            "status", "disconnect" -> """{"status":"idle"}"""
            "tailscale" -> tunnelSnapshot()
            "routes" -> """{"target_device_id":"node-peer","generated_at":1000000,"routes":[{"route_id":"$routeId","target_device_id":"node-peer","source":"$routeSource","name":"测试伙伴","path":"derp","available":true,"expires_at":1030000,"grant":"$routeGrant"}]}"""
            "connect" -> {
                connectFailure?.let { throw InputFailure(it) }
                serial++
                val id = serial.toString(16).padStart(32, '0')
                mediaPhase = "waiting_for_frame"
                tsView(session = id, route = routeId).tsEdit("generation" to JsonPrimitive(serial)).also { sessions[id] = it }.toString()
            }
            "tailnet_media" -> {
                val id = request.requiredText("session_id")
                val before = sessions.getValue(id)
                when (request.requiredText("op")) {
                    "get" -> before.toString()
                    "cancel" -> if (before.text("state") == "cancelled") before.toString()
                        else successor(before, "cancelled").also { sessions[id] = it }.toString()
                    else -> error("unsupported")
                }
            }
            "media.snapshot" -> {
                val auth = requireNotNull(active)
                mediaSnapshot(mediaPhase).tsEdit("context" to mediaContext(auth.sessionId).tsEdit(
                    "generation" to JsonPrimitive(auth.generation))).toString()
            }
            "media.events" -> """{"schema_version":1,"events":[],"oldest_seq":0,"latest_seq":0,"next_after_seq":0,"gap":false}"""
            "media.stop" -> { mediaPhase = "closed"; accepted() }
            else -> error("unsupported")
        }
    }
    override fun shutdown() = Unit
}
