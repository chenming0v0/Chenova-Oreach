// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ConnectionStore(private val engine: EnginePort, private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(ConnectionState())
    val state = mutable.asStateFlow()
    private val gate = Mutex()
    private var operation: Job? = null
    private var generation = 0
    private var targetGeneration = 0

    suspend fun observe() {
        refresh()
        while (true) {
            delay(2_000)
            if (!mutable.value.busy && mutable.value.info != null) refreshStatus()
        }
    }

    fun reload() {
        if (!mutable.value.busy) scope.launch { refresh() }
    }

    private suspend fun refresh() = gate.withLock {
        if (mutable.value.busy) return@withLock
        val ticket = generation
        try {
            val info = readInfo(call("info"))
            val status = call("status")
            if (ticket == generation && !mutable.value.busy) {
                mutable.value = mutable.value.copy(info = info, notice = null,
                    routes = if (mutable.value.routes.routes.isEmpty()) RouteSelection(availableRoutes(AccountState(), info)) else mutable.value.routes,
                ).withStatus(status)
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (ticket == generation && !mutable.value.busy) {
                mutable.value = mutable.value.copy(phase = LinkPhase.Failed, notice = noticeFor(error))
            }
        }
    }

    private suspend fun refreshStatus() = gate.withLock {
        if (mutable.value.busy) return@withLock
        val ticket = generation
        try {
            val status = call("status")
            if (ticket == generation && !mutable.value.busy) mutable.value = mutable.value.withStatus(status)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (ticket == generation && !mutable.value.busy) {
                mutable.value = mutable.value.copy(phase = LinkPhase.Failed, rttMs = null, latency = null, notice = noticeFor(error))
            }
        }
    }

    fun updateRoutes(account: AccountState) {
        mutable.value = mutable.value.copy(routes = mutable.value.routes.copy(
            routes = availableRoutes(account, mutable.value.info, mutable.value.latency),
        ))
    }

    fun selectRoute(id: String?) {
        mutable.value = mutable.value.copy(routes = mutable.value.routes.choose(id))
    }

    fun clearTargetLatency() {
        targetGeneration++
        mutable.value = mutable.value.copy(latency = null, rttMs = null, probeReply = null,
            routes = mutable.value.routes.copy(routes = mutable.value.routes.routes.map {
                if (it.latency?.target == LatencyTarget.Device) it.copy(latency = null) else it
            }))
    }

    fun listen(advertiseAddress: String) {
        if (!mutable.value.canStart) return
        runOperation("正在创建短期邀请", LinkPhase.Idle) {
            val reply = call("listen", buildJsonObject {
                put("bind_addr", "0.0.0.0:0")
                if (advertiseAddress.isNotBlank()) put("advertise_addr", advertiseAddress.trim())
            })
            if (reply.requiredText("status") != "listening") throw InputFailure("invalid_response")
            val invite = reply.requiredText("invite")
            if (!invite.startsWith("ornova://")) throw InputFailure("invalid_response")
            mutable.value.copy(
                phase = LinkPhase.Listening, invite = invite,
                address = reply.requiredText("address"), expiresAt = reply.requiredText("expires_at"),
            )
        }
    }

    fun connect(invitation: String, expectedPeerDeviceId: String = "") {
        if (!mutable.value.canStart) return
        val invite = invitation.trim()
        if (!invite.startsWith("ornova://") || invite.length > 16_384) {
            mutable.value = mutable.value.copy(notice = noticeForCode("invalid_input"))
            return
        }
        val selection = mutable.value.routes
        val payload = try { invitationPayload(invite, selection) } catch (error: Exception) {
            mutable.value = mutable.value.copy(notice = noticeFor(error))
            return
        }
        clearTargetLatency()
        runOperation("正在验证邀请并完成加密握手", LinkPhase.Connecting) {
            val reply = call("connect", payload)
            if (reply.requiredText("status") != "connected" || reply.requiredText("transport") != mutable.value.info?.transport) {
                throw InputFailure("invalid_response")
            }
            val peer = reply.requiredText("peer_device_id")
            if (expectedPeerDeviceId.isNotBlank() && peer != expectedPeerDeviceId.trim()) {
                call("disconnect")
                throw InputFailure("identity_changed")
            }
            mutable.value.copy(
                phase = LinkPhase.Connected, sessionId = reply.requiredText("session_id"),
                activeRouteName = selection.effective()?.name,
                peerDeviceId = reply.requiredText("peer_device_id"), invite = null,
                address = null, expiresAt = null, rttMs = null, probeReply = null,
            )
        }
    }

    fun probe(message: String) {
        if (mutable.value.phase != LinkPhase.Connected || mutable.value.busy) return
        if (message.isBlank() || message.encodeToByteArray().size > 495) {
            mutable.value = mutable.value.copy(notice = noticeForCode("invalid_input"))
            return
        }
        val targetTicket = targetGeneration
        runOperation("正在执行加密往返探测", LinkPhase.Connected, targetTicket) {
            val reply = call("probe", buildJsonObject { put("message", message) })
            val rtt = reply.number("rtt_ms") ?: throw InputFailure("invalid_response")
            if (reply.requiredText("message") != message || !rtt.isFinite() || rtt < 0) {
                throw InputFailure("invalid_response")
            }
            if (targetTicket != targetGeneration) return@runOperation mutable.value.copy(rttMs = null, latency = null, probeReply = null)
            mutable.value.copy(rttMs = rtt, probeReply = message,
                latency = LatencySample(LatencyTarget.Device, mutable.value.peerDeviceId ?: throw InputFailure("invalid_response"),
                    Clock.System.now().toEpochMilliseconds(), rtt, sessionId = mutable.value.sessionId))
        }
    }

    fun disconnect() {
        if (mutable.value.phase == LinkPhase.Stopping) return
        val previous = operation
        val ticket = ++generation
        mutable.value = mutable.value.copy(
            busy = true, phase = LinkPhase.Stopping, activity = "正在关闭连接与监听", notice = null,
            invite = null, rttMs = null, latency = null, probeReply = null,
        )
        operation = scope.launch {
            // 等待已进入原生层的有界请求退出，再关闭资源，防止迟到的握手重建连接。
            previous?.cancelAndJoin()
            gate.withLock {
                try {
                    val reply = call("disconnect")
                    if (reply.requiredText("status") != "idle") throw InputFailure("invalid_response")
                    if (generation == ticket) mutable.value = ConnectionState(info = mutable.value.info, phase = LinkPhase.Idle, routes = mutable.value.routes)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    if (generation == ticket) mutable.value = mutable.value.copy(
                        phase = LinkPhase.Failed, notice = noticeFor(error), busy = false, activity = null,
                    )
                }
            }
        }
    }

    private fun runOperation(label: String, phase: LinkPhase, targetTicket: Int? = null, block: suspend () -> ConnectionState) {
        if (mutable.value.busy) return
        val ticket = ++generation
        mutable.value = mutable.value.copy(busy = true, phase = phase, activity = label, notice = null)
        operation = scope.launch {
            gate.withLock {
                try {
                    val result = block()
                    if (ticket == generation) mutable.value = result.copy(busy = false, activity = null)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    if (ticket == generation) mutable.value = mutable.value.copy(
                        busy = false, phase = LinkPhase.Failed, activity = null, notice = noticeFor(error),
                        invite = null, rttMs = null, probeReply = null,
                        latency = if (phase == LinkPhase.Connected && targetTicket == targetGeneration && mutable.value.peerDeviceId != null)
                            LatencySample(LatencyTarget.Device, mutable.value.peerDeviceId!!, Clock.System.now().toEpochMilliseconds(),
                                reachable = false, sessionId = mutable.value.sessionId) else null,
                    )
                }
            }
        }
    }

    private suspend fun call(operation: String, payload: JsonObject = buildJsonObject {}) =
        parseObject(engine.request(operation, payload.toString()))
}
