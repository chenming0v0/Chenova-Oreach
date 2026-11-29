// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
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

class ConnectionStore(private val engine: EnginePort, private val scope: CoroutineScope,
    secrets: SecretStore? = null, dispatcher: CoroutineDispatcher = Dispatchers.Default) {
    private val trust = secrets?.let { PeerTrustStore(it, dispatcher) }
    private var transientAttempt: PeerAttempt? = null
    private var attempt: PeerAttempt?
        get() = if (trust != null) trust.activeAttempt else transientAttempt
        set(value) { transientAttempt = value; trust?.activeAttempt = value }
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
                val result = checkedStatus(mutable.value.copy(info = info, notice = null,
                    routes = if (mutable.value.routes.routes.isEmpty()) RouteSelection(availableRoutes(AccountState(), info)) else mutable.value.routes,
                ), status)
                if (ticket == generation && !mutable.value.busy) mutable.value = result
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (ticket == generation && !mutable.value.busy) {
                mutable.value = failed(mutable.value, error)
            }
        }
    }

    private suspend fun refreshStatus() = gate.withLock {
        if (mutable.value.busy) return@withLock
        val ticket = generation
        try {
            val status = call("status")
            if (ticket == generation && !mutable.value.busy) {
                val result = checkedStatus(mutable.value, status)
                if (ticket == generation && !mutable.value.busy) mutable.value = result
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (ticket == generation && !mutable.value.busy) {
                mutable.value = failed(mutable.value, error)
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

    fun selectDevice(device: SavedDevice?) {
        if (mutable.value.busy) return
        clearTargetLatency()
        mutable.value = mutable.value.copy(selectedDevice = device, deviceChoices = emptyList(),
            pairingConflict = null, repairConfirmation = false, repairAuthorized = false)
    }

    fun selectDeviceId(id: String, candidates: List<SavedDevice>) {
        if (mutable.value.busy) return
        val matches = candidates.filter { it.id == id }.distinctBy { it.trustKey }
        selectDevice(matches.singleOrNull() ?: id.takeIf { it.isNotBlank() }?.let { SavedDevice(it, it) })
        if (matches.size > 1) mutable.value = mutable.value.copy(selectedDevice = null, deviceChoices = matches)
    }

    fun requestRepair() {
        if (!mutable.value.busy && mutable.value.pairingConflict != null) {
            mutable.value = mutable.value.copy(repairConfirmation = true)
        }
    }

    fun cancelRepair() { mutable.value = mutable.value.copy(repairConfirmation = false) }

    fun confirmRepair() {
        val current = mutable.value
        val conflict = current.pairingConflict ?: return
        if (!current.repairConfirmation || current.busy || current.selectedDevice?.trustKey != conflict.device.trustKey) return
        // 确认只放行下一次握手；旧记录在新身份认证且用户再次记住前保持不变。
        disconnect(repair = true)
    }

    fun rememberPeer() {
        val current = mutable.value
        val peer = current.authenticatedPeer ?: return
        val repository = trust ?: return
        if (current.busy || current.phase != LinkPhase.Connected || peer.remembered) return
        runOperation("正在安全保存已认证身份", LinkPhase.Connected) {
            repository.remember(peer)
            attempt = PeerAttempt(peer.device, peer.publicKey)
            mutable.value.copy(authenticatedPeer = peer.copy(remembered = true), pairingConflict = null,
                selectedDevice = mutable.value.selectedDevice ?: peer.device)
        }
    }

    private suspend fun prepareAttempt(device: SavedDevice?): PeerAttempt {
        val pin = device?.let { trust?.read(it) }
        val repair = mutable.value.repairAuthorized && mutable.value.pairingConflict?.device?.trustKey == device?.trustKey
        mutable.value = mutable.value.copy(repairAuthorized = false)
        return PeerAttempt(device, if (repair) null else pin, if (repair) pin else null).also { attempt = it }
    }

    fun listen(advertiseAddress: String) {
        if (!mutable.value.canStart) return
        val device = mutable.value.selectedDevice
        runOperation("正在创建短期邀请", LinkPhase.Idle) {
            val context = prepareAttempt(device)
            val reply = call("listen", context.payload(buildJsonObject {
                put("bind_addr", "0.0.0.0:0")
                if (advertiseAddress.isNotBlank()) put("advertise_addr", advertiseAddress.trim())
            }))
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
        if (!invite.startsWith("ornova://") || invite.encodeToByteArray().size > 24 * 1024) {
            mutable.value = mutable.value.copy(notice = noticeForCode("invalid_input"))
            return
        }
        val device = mutable.value.selectedDevice ?: expectedPeerDeviceId.trim().takeIf { it.isNotBlank() }?.let { SavedDevice(it, it) }
        val selection = mutable.value.routes
        val payload = try { invitationPayload(invite, selection) } catch (error: Exception) {
            mutable.value = mutable.value.copy(notice = noticeFor(error))
            return
        }
        clearTargetLatency()
        runOperation("正在验证邀请并完成加密握手", LinkPhase.Connecting) {
            val context = prepareAttempt(device)
            val reply = call("connect", context.payload(payload))
            coroutineContext.ensureActive()
            checkedStatus(mutable.value, reply, requireConnected = true).copy(activeRouteName = selection.effective()?.name)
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

    fun disconnect() = disconnect(repair = false)

    private fun disconnect(repair: Boolean) {
        if (mutable.value.phase == LinkPhase.Stopping) return
        val previous = operation
        val ticket = ++generation
        mutable.value = mutable.value.copy(
            busy = true, phase = LinkPhase.Stopping, activity = "正在关闭连接与监听", notice = null,
            invite = null, rttMs = null, latency = null, probeReply = null, authenticatedPeer = null,
            repairConfirmation = false, repairAuthorized = false,
        )
        operation = scope.launch {
            // 等待已进入原生层的有界请求退出，再关闭资源，防止迟到的握手重建连接。
            previous?.cancelAndJoin()
            gate.withLock {
                try {
                    val reply = call("disconnect")
                    if (reply.requiredText("status") != "idle") throw InputFailure("invalid_response")
                    if (generation == ticket) {
                        attempt = null
                        val current = mutable.value
                        mutable.value = ConnectionState(info = current.info, phase = LinkPhase.Idle, routes = current.routes,
                            selectedDevice = current.selectedDevice, deviceChoices = current.deviceChoices,
                            pairingConflict = current.pairingConflict, repairAuthorized = repair)
                    }
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    if (generation == ticket) mutable.value = mutable.value.copy(
                        phase = LinkPhase.Failed, notice = noticeFor(error), busy = false, activity = null,
                    )
                }
            }
        }
    }

    private suspend fun checkedStatus(current: ConnectionState, json: JsonObject, requireConnected: Boolean = false): ConnectionState {
        val connected = json.text("status") == "connected"
        try {
            if (requireConnected && !connected) throw InputFailure("invalid_response")
            val result = current.withStatus(json)
            if (!connected) {
                if (result.phase == LinkPhase.Idle) attempt = null
                return if (result.phase == LinkPhase.Failed) failed(result, InputFailure(result.notice?.code ?: "unavailable")) else result
            }
            val peer = result.authenticatedPeer ?: throw InputFailure("invalid_response")
            val context = attempt
            val device = context?.device ?: peer.device
            val pin = context?.expectedPublicKey ?: if (context?.replacesPublicKey == null) trust?.read(device) else null
            if ((pin != null && pin != peer.publicKey) ||
                (context?.device != null && pin == null && context.replacesPublicKey == null && device.id != peer.deviceId)) {
                attempt = PeerAttempt(device, pin)
                throw InputFailure("identity_changed")
            }
            attempt = PeerAttempt(device, pin, context?.replacesPublicKey)
            val remembered = trust?.read(device) == peer.publicKey
            return result.copy(authenticatedPeer = peer.copy(device = device, remembered = remembered,
                replacesPublicKey = context?.replacesPublicKey ?: pin),
                pairingConflict = null, repairConfirmation = false)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            // 数据不完整或身份不符时关闭原生会话，禁止留下无法核验的活动连接。
            if (connected || requireConnected) {
                try { call("disconnect") } catch (cancelled: CancellationException) { throw cancelled
                } catch (_: Exception) { /* 保留身份校验的原始错误，用户仍可再次停止连接。 */ }
            }
            throw error
        }
    }

    private fun failed(current: ConnectionState, error: Exception): ConnectionState {
        val notice = noticeFor(error)
        val context = attempt
        val conflict = if (notice.code == "identity_changed" && context?.device != null && context.expectedPublicKey != null)
            PairingConflict(context.device, context.expectedPublicKey) else current.pairingConflict
        return current.copy(phase = LinkPhase.Failed, busy = false, activity = null, notice = notice,
            peerDeviceId = null, sessionId = null, authenticatedPeer = null, invite = null, address = null, expiresAt = null,
            rttMs = null, latency = null, probeReply = null, pairingConflict = conflict,
            selectedDevice = conflict?.device ?: current.selectedDevice, repairConfirmation = false, repairAuthorized = false)
    }

    private fun runOperation(label: String, phase: LinkPhase, targetTicket: Int? = null, block: suspend () -> ConnectionState) {
        if (mutable.value.busy) return
        val ticket = ++generation
        mutable.value = mutable.value.copy(busy = true, phase = phase, activity = label, notice = null)
        operation = scope.launch {
            gate.withLock {
                try {
                    coroutineContext.ensureActive()
                    if (ticket != generation) return@withLock
                    val result = block()
                    coroutineContext.ensureActive()
                    if (ticket == generation) mutable.value = result.copy(busy = false, activity = null)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    if (ticket == generation) {
                        val current = mutable.value
                        mutable.value = failed(current, error).copy(
                            latency = if (phase == LinkPhase.Connected && targetTicket == targetGeneration && current.peerDeviceId != null)
                                LatencySample(LatencyTarget.Device, current.peerDeviceId, Clock.System.now().toEpochMilliseconds(),
                                    reachable = false, sessionId = current.sessionId) else null,
                        )
                    }
                }
            }
        }
    }

    private suspend fun call(operation: String, payload: JsonObject = buildJsonObject {}) =
        parseObject(engine.request(operation, payload.toString()))
}
