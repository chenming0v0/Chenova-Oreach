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
    secrets: SecretStore? = null, dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val media: MediaStore? = null) {
    private val discovery = RouteDiscovery(engine)
    private var accountContext = AccountState()
    private var tailscaleContext = TailscaleState()
    private var routeGeneration = 0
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
    private var tailnetAttempt: TailnetMediaAttempt? = null

    suspend fun observe() {
        refresh()
        while (true) {
            delay(2_000)
            if (!mutable.value.busy && mutable.value.info != null) refreshStatus()
            else if (mutable.value.phase == LinkPhase.Connecting) refreshConnecting()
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
            val status = connectionStatus()
            if (ticket == generation && !mutable.value.busy) {
                val result = checkedStatus(mutable.value.copy(info = info, notice = null,
                    routes = if (mutable.value.routes.routes.isEmpty()) RouteSelection(availableRoutes(AccountState(), info)) else mutable.value.routes,
                ), status)
                if (ticket == generation && !mutable.value.busy) mutable.value = result
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (ticket == generation && !mutable.value.busy) {
                if (tailnetAttempt != null) {
                    media?.stop()
                    try { closeConnection() } catch (cancelled: CancellationException) { throw cancelled
                    } catch (_: Exception) { /* 保留本次失败，允许重试停止。 */ }
                }
                if (ticket == generation) mutable.value = failed(mutable.value, error)
            }
        }
    }

    private suspend fun refreshStatus() = gate.withLock {
        if (mutable.value.busy) return@withLock
        val ticket = generation
        try {
            val status = connectionStatus()
            if (ticket == generation && !mutable.value.busy) {
                val result = checkedStatus(mutable.value, status)
                if (ticket == generation && !mutable.value.busy) mutable.value = result
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            if (ticket == generation && !mutable.value.busy) {
                if (tailnetAttempt != null) {
                    media?.stop()
                    try { closeConnection() } catch (cancelled: CancellationException) { throw cancelled
                    } catch (_: Exception) { /* 保留本次失败，允许重试停止。 */ }
                }
                if (ticket == generation) mutable.value = failed(mutable.value, error)
            }
        }
    }

    private suspend fun refreshConnecting() {
        val ticket = generation
        try {
            val status = connectionStatus()
            if (ticket == generation && mutable.value.phase == LinkPhase.Connecting && status.text("status") == "awaiting_approval") {
                mutable.value = mutable.value.copy(activity = "正在与设备建立加密连接", controlSessionId = status.text("control_session_id"))
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { /* 连接请求负责报告最终错误。 */ }
    }

    fun updateRoutes(account: AccountState, tailscale: TailscaleState = tailscaleContext) {
        accountContext = account
        tailscaleContext = tailscale
        val current = mutable.value
        val routes = if (current.routeTarget == null) availableRoutes(account, current.info)
        else current.routes.routes.map { route ->
            val valid = when (route.source) {
                RouteSource.Official, RouteSource.SelfHosted -> route.profileId?.let { account.controls[it] }?.usableAt(nowMillis() / 1000) == true &&
                    account.identities.any { it.id == route.profileId && it.validAt(nowMillis() / 1000) }
                RouteSource.Tailscale -> tailscale.loggedIn
                RouteSource.Direct -> true
            }
            if (valid) route else route.copy(available = false, reason = "来源身份已退出或失效，请重新登录并刷新")
        }
        mutable.value = current.copy(routes = current.routes.copy(routes = routes))
        if (tailnetAttempt?.view?.terminal != true && tailnetAttempt != null && !tailscale.loggedIn) disconnect()
        val profileId = attempt?.device?.profileId
        if (attempt?.purpose == SessionPurpose.RemoteControl && profileId != null &&
            (account.controls[profileId]?.usableAt(nowMillis() / 1000) != true ||
                account.identities.none { it.id == profileId && it.validAt(nowMillis() / 1000) })) disconnect()
    }

    fun selectRoute(id: String?) {
        mutable.value = mutable.value.copy(routes = mutable.value.routes.choose(id, nowMillis()))
    }

    fun invalidateRoutes() {
        routeGeneration++
        mutable.value = mutable.value.copy(routeTarget = null, routesBusy = false, routeNotice = null,
            routes = mutable.value.routes.copy(routes = availableRoutes(accountContext, mutable.value.info)))
        clearTargetLatency()
    }

    fun discoverRoutes(target: String, port: String = "", network: String = "udp", invite: String = "",
        purpose: SessionPurpose = SessionPurpose.Diagnostic) {
        if (mutable.value.routesBusy) return
        val ticket = ++routeGeneration
        val id = target.trim()
        val accounts = accountContext
        val ts = tailscaleContext
        mutable.value = mutable.value.copy(routesBusy = true, routeNotice = null, routeTarget = id, purpose = purpose,
            routes = mutable.value.routes.copy(routes = emptyList()))
        scope.launch {
            try {
                val portNumber = port.trim().takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: throw InputFailure("invalid_input") }
                val routes = discovery.discover(id, accounts, ts, portNumber, network, invite, purpose)
                if (ticket == routeGeneration) {
                    mutable.value = mutable.value.copy(routes = mutable.value.routes.copy(routes = routes))
                    updateRoutes(accountContext, tailscaleContext)
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (ticket == routeGeneration) mutable.value = mutable.value.copy(routeNotice = noticeFor(error))
            } finally {
                if (ticket == routeGeneration) mutable.value = mutable.value.copy(routesBusy = false)
            }
        }
    }

    fun connectTarget(target: String, purpose: SessionPurpose = SessionPurpose.Diagnostic, userConfirmed: Boolean = false, expectedRouteId: String? = null) {
        if (!mutable.value.canStart || media?.state?.value?.retainsResources == true) return
        if (purpose == SessionPurpose.RemoteControl && (!userConfirmed || media?.available(MediaRole.Client) != true)) {
            mutable.value = mutable.value.copy(notice = noticeForCode(if (!userConfirmed) "permission_denied" else "unsupported")); return
        }
        val id = target.trim()
        val route = mutable.value.routes.effective(id, nowMillis())
        if (route == null || mutable.value.routeTarget != id || (expectedRouteId != null && route.id != expectedRouteId)) {
            val selected = mutable.value.routes.routes.firstOrNull { it.id == mutable.value.routes.selectedId }
            mutable.value = mutable.value.copy(notice = noticeForCode(if (selected?.expiresAt?.let { it <= nowMillis() } == true) "route_expired" else "route_unavailable"))
            return
        }
        if (route.grant != (if (route.source == RouteSource.Tailscale && purpose == SessionPurpose.Diagnostic) "transport_socket" else purpose.wire) ||
            (purpose == SessionPurpose.RemoteControl && route.source !in listOf(RouteSource.Official, RouteSource.SelfHosted, RouteSource.Tailscale))) {
            mutable.value = mutable.value.copy(notice = noticeForCode("authorization_denied")); return
        }
        val selected = mutable.value.selectedDevice
        if (selected != null && selected.id != id) { mutable.value = mutable.value.copy(notice = noticeForCode("source_mismatch")); return }
        val device = SavedDevice(id, selected?.name ?: route.name, route.profileId ?: if (route.source == RouteSource.Tailscale) TAILSCALE_IDENTITY else null)
        clearTargetLatency()
        runOperation("正在通过所选线路请求连接", LinkPhase.Connecting) {
            tailnetAttempt = if (route.source == RouteSource.Tailscale && purpose == SessionPurpose.RemoteControl)
                TailnetMediaAttempt(route.id, id, MediaRole.Client) else null
            if (tailnetAttempt != null) mutable.value = mutable.value.copy(tailnetSession = null, routes = mutable.value.routes.copy(
                routes = mutable.value.routes.routes.map { if (it.id == route.id) it.copy(available = false, reason = "本次线路已消费，请刷新并重新确认") else it }))
            val context = if (route.source == RouteSource.Tailscale) PeerAttempt(null, null).also { attempt = null } else prepareAttempt(device)
            attempt = context.copy(purpose = purpose, mediaRole = if (purpose == SessionPurpose.RemoteControl) MediaRole.Client else null)
            mutable.value = mutable.value.copy(purpose = purpose)
            val payload = buildJsonObject {
                routePayload(route, id, nowMillis()).forEach { (key, value) -> put(key, value) }
                if (purpose == SessionPurpose.RemoteControl) { put("requested_grant", purpose.wire); put("user_confirmed", userConfirmed) }
            }
            val reply = call("connect", context.payload(payload))
            coroutineContext.ensureActive()
            if (reply.text("route_id") != route.id || reply.text("source") != when (route.source) {
                RouteSource.Official -> "official"; RouteSource.SelfHosted -> "self_hosted"; RouteSource.Tailscale -> "tailscale"; RouteSource.Direct -> "direct"
            } || (route.profileId != null && reply.text("profile_id") != route.profileId) ||
                (route.source == RouteSource.Tailscale && reply.text("peer_id") != id)) {
                closeConnection(); throw InputFailure("source_mismatch")
            }
            checkedStatus(mutable.value, reply, requireConnected = true, allowTransport = route.source == RouteSource.Tailscale)
                .copy(activeRouteName = route.name, activeRouteId = route.id, activeProfileId = route.profileId, activePath = route.path)
        }
    }

    suspend fun issueAssistCode(profileId: String): AssistCode {
        val reply = call("control_plane", buildJsonObject { put("op", "issue_assist_code"); put("profile_id", profileId) })
        val code = reply.requiredText("verification_code")
        val expires = reply.integer("expires_at") ?: throw InputFailure("invalid_response")
        if (!Regex("[0-9A-Z]{10}").matches(code) || expires <= nowMillis() / 1000) throw InputFailure("invalid_response")
        return AssistCode(code, expires)
    }

    fun connectAssist(profileId: String, account: String, code: String, routeProfileId: String?) {
        if (!mutable.value.canStart || media?.available(MediaRole.Client) != true || media.state.value.retainsResources) throw InputFailure("invalid_state")
        if (!Regex("[a-z0-9_]{3,32}").matches(account) || !Regex("[0-9A-Z]{10}").matches(code)) throw InputFailure("invalid_input")
        val purpose = SessionPurpose.RemoteControl
        media.prepareNextStart()
        runOperation("正在建立远程协助", LinkPhase.Connecting) {
            attempt = prepareAttempt(null).copy(expectedProfileId = profileId, purpose = purpose, mediaRole = MediaRole.Client)
            val reply = call("control_plane", buildJsonObject {
                put("op", "connect_assist"); put("profile_id", profileId); put("target_account", account); put("verification_code", code)
                put("idempotency_key", decisionKey())
                routeProfileId?.let { put("route_profile_id", it) }
            })
            checkedStatus(mutable.value.copy(purpose = purpose), reply, requireConnected = true)
        }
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
        invalidateRoutes()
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
        if (current.busy || media?.state?.value?.stopping == true || current.phase !in listOf(LinkPhase.Connected, LinkPhase.MediaAuthorized) || peer.remembered) return
        runOperation("正在安全保存已认证身份", current.phase) {
            repository.remember(peer)
            attempt = (attempt ?: PeerAttempt(peer.device, peer.publicKey)).copy(device = peer.device, expectedPublicKey = peer.publicKey)
            mutable.value.copy(authenticatedPeer = peer.copy(remembered = true), pairingConflict = null,
                selectedDevice = mutable.value.selectedDevice ?: peer.device)
        }
    }

    private suspend fun prepareAttempt(device: SavedDevice?): PeerAttempt {
        tailnetAttempt = null
        mutable.value = mutable.value.copy(tailnetSession = null)
        val pin = device?.let { trust?.read(it) }
        val repair = mutable.value.repairAuthorized && mutable.value.pairingConflict?.device?.trustKey == device?.trustKey
        mutable.value = mutable.value.copy(repairAuthorized = false)
        return PeerAttempt(device, if (repair) null else pin, if (repair) pin else null).also { attempt = it }
    }

    fun listen(advertiseAddress: String) {
        if (!mutable.value.canStart || media?.state?.value?.retainsResources == true) return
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
        if (!mutable.value.canStart || media?.state?.value?.retainsResources == true) return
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
            checkedStatus(mutable.value, reply, requireConnected = true).copy(activeRouteName = "Ornova 直连")
        }
    }

    fun canApprove(session: ControlSession): Boolean = session.grant == SessionPurpose.Diagnostic.wire ||
        (session.grant == SessionPurpose.RemoteControl.wire && media?.available(MediaRole.Host) == true)

    internal fun joinSameAccount(profile: ControlProfile, session: ControlSession) = attachControl(profile, session, automatic = true)

    fun acceptControl(profile: ControlProfile, session: ControlSession) = attachControl(profile, session, automatic = false)

    private fun attachControl(profile: ControlProfile, session: ControlSession, automatic: Boolean) {
        if (!mutable.value.canStart || media?.state?.value?.retainsResources == true) throw InputFailure("invalid_state")
        profile.requireSession(session, nowMillis() / 1000, decision = !automatic)
        if (automatic && (session.target.deviceId != profile.deviceId || session.state !in listOf("pending", "accepted") ||
                session.grant != SessionPurpose.RemoteControl.wire)) throw InputFailure("authorization_denied")
        if (!profile.listeningAt(nowMillis() / 1000)) throw InputFailure("permission_denied")
        if (!canApprove(session) || session.wireVersion != "ornova/0.2") throw InputFailure("unsupported")
        val purpose = if (session.grant == SessionPurpose.RemoteControl.wire) SessionPurpose.RemoteControl else SessionPurpose.Diagnostic
        if (purpose == SessionPurpose.RemoteControl && (session.target.deviceId != mutable.value.info?.deviceId ||
            session.target.publicKey != mutable.value.info?.publicKey)) throw InputFailure("identity_changed")
        val device = SavedDevice(session.initiator.deviceId, session.initiator.deviceId, profile.profileId)
        if (purpose == SessionPurpose.RemoteControl) media?.prepareNextStart()
        runOperation("正在建立设备连接", LinkPhase.Connecting) {
            val context = prepareAttempt(device)
            if (context.expectedPublicKey != null && context.expectedPublicKey != session.initiator.publicKey) throw InputFailure("identity_changed")
            // 本次明确确认的公钥也约束随后 status 报告的认证身份。
            attempt = context.copy(confirmedPublicKey = session.initiator.publicKey, expectedSessionId = session.id, expectedProfileId = profile.profileId,
                purpose = purpose, mediaRole = if (purpose == SessionPurpose.RemoteControl) MediaRole.Host else null)
            val payload = if (automatic) buildJsonObject {
                put("op", "join_same_account"); put("profile_id", session.profileId); put("session_id", session.id)
                put("expected_revision", session.revision); put("expected_peer_public_key", session.initiator.publicKey)
            } else approvalPayload(session, decisionKey())
            val reply = call("control_plane", payload)
            val accepted = try { readControlSession(profile.profileId, reply) } catch (error: Exception) { call("disconnect"); throw error }
            if (accepted.id != session.id || accepted.state != "accepted" || accepted.initiator != session.initiator ||
                accepted.target != session.target || accepted.grant != session.grant || accepted.wireVersion != session.wireVersion ||
                accepted.revision < session.revision || (session.state == "pending" && accepted.revision == session.revision) ||
                !accepted.activeAt(nowMillis() / 1000)) {
                call("disconnect"); throw InputFailure("invalid_response")
            }
            mutable.value.copy(phase = LinkPhase.Connecting, purpose = purpose, activeProfileId = profile.profileId, controlSessionId = session.id,
                activeRouteName = accountContext.profiles.firstOrNull { it.id == profile.profileId }?.name)
        }
    }

    internal fun tailnetHostNotice() = mutable.value.tailnetHostNotice(tailscaleContext.loggedIn,
        media?.platformState ?: MediaPlatformState(), media?.state?.value?.retainsResources == true)

    fun canApproveTailnet() = tailnetHostNotice() == null

    internal fun joinSameAccountTailnet(session: TailnetMediaSession) = attachTailnet(session, automatic = true)

    internal fun acceptTailnet(session: TailnetMediaSession) = attachTailnet(session, automatic = false)

    private fun attachTailnet(session: TailnetMediaSession, automatic: Boolean) {
        val ready = if (automatic) tailscaleContext.loggedIn && mutable.value.canStart &&
            media?.available(MediaRole.Host) == true && !media.state.value.retainsResources else canApproveTailnet()
        if (!ready || !session.canDecide(nowMillis() / 1000)) throw InputFailure("permission_denied")
        media?.prepareNextStart()
        runOperation("正在建立 Tailscale 连接", LinkPhase.Connecting) {
            attempt = null
            tailnetAttempt = TailnetMediaAttempt(session.routeId, session.peerId, MediaRole.Host, session)
            mutable.value = mutable.value.copy(purpose = SessionPurpose.RemoteControl, tailnetSession = session,
                activeRouteName = session.peerName, activePath = "Tailscale")
            val payload = if (automatic) buildJsonObject {
                put("op", "join_same_account"); put("session_id", session.sessionId)
                put("expected_revision", kotlinx.serialization.json.JsonPrimitive(requireNotNull(session.revision)))
                put("expected_peer_id", session.peerId)
            } else session.decisionPayload(accept = true)
            val reply = call("tailnet_media", payload)
            coroutineContext.ensureActive()
            val result = checkedStatus(mutable.value, reply)
            if (result.tailnetSession?.state !in listOf("accepted", "active", "rejected", "cancelled", "expired", "closed")) {
                closeConnection(); throw InputFailure("invalid_response")
            }
            result
        }
    }

    private suspend fun connectionStatus(): JsonObject {
        val session = tailnetAttempt?.view ?: return call("status")
        return call("tailnet_media", buildJsonObject { put("op", "get"); put("session_id", session.sessionId) })
    }

    private fun checkedTailnetStatus(current: ConnectionState, value: JsonObject): ConnectionState {
        val context = tailnetAttempt ?: throw InputFailure("authorization_denied")
        val view = context.read(value)
        if (view.terminal) media?.stop()
        else if (view.status == "media_authorized") handoffMedia(current, view.authorization())
        return current.withTailnet(view)
    }

    private fun handoffMedia(current: ConnectionState, authorization: MediaAuthorization) {
        // 轮询和续租可能重复返回同一授权，媒体失败回收时也不能用旧授权再次启动。
        if (current.mediaAuthorization?.copy(expiresAt = authorization.expiresAt) != authorization)
            (media ?: throw InputFailure("unsupported")).authorized(authorization)
    }

    private suspend fun closeConnection() {
        val context = tailnetAttempt
        context?.cancelled = true
        val session = context?.view
        if (session == null) {
            if (call("disconnect").text("status") != "idle") throw InputFailure("invalid_response")
        } else {
            val closed = readTailnetMediaSession(call("tailnet_media", buildJsonObject {
                put("op", "cancel"); put("session_id", session.sessionId)
            }))
            session.requireSuccessor(closed)
            if (!closed.terminal) throw InputFailure("invalid_response")
            if (tailnetAttempt === context) context?.view = closed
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
            if (mutable.value.activeRouteId != null && (reply.text("route_id") != mutable.value.activeRouteId ||
                reply.text("session_id") != mutable.value.sessionId || reply.text("peer_device_id") != mutable.value.peerDeviceId ||
                reply.text("target") != "device" || reply.integer("measured_at") == null)) throw InputFailure("invalid_response")
            if (targetTicket != targetGeneration) return@runOperation mutable.value.copy(rttMs = null, latency = null, probeReply = null)
            mutable.value.copy(rttMs = rtt, probeReply = message,
                latency = LatencySample(LatencyTarget.Device, mutable.value.peerDeviceId ?: throw InputFailure("invalid_response"),
                    reply.integer("measured_at") ?: nowMillis(), rtt, sessionId = mutable.value.sessionId, routeId = mutable.value.activeRouteId))
        }
    }

    fun disconnect() = disconnect(repair = false)

    private fun disconnect(repair: Boolean) {
        media?.stop()
        if (mutable.value.phase == LinkPhase.Stopping) return
        val previous = operation
        val ticket = ++generation
        mutable.value = mutable.value.copy(
            busy = true, phase = LinkPhase.Stopping, activity = "正在关闭连接与监听", notice = null,
            invite = null, rttMs = null, latency = null, probeReply = null, authenticatedPeer = null,
            repairConfirmation = false, repairAuthorized = false,
        )
        operation = scope.launch {
            // 先通知 core 取消最长 85 秒的审批等待，再等待迟到结果退出并最终清理。
            if (previous?.isActive == true) {
                try { closeConnection() } catch (cancelled: CancellationException) { throw cancelled
                } catch (_: Exception) { /* 下方最终关闭仍会报告结果。 */ }
            }
            previous?.cancelAndJoin()
            gate.withLock {
                try {
                    closeConnection()
                    if (generation == ticket) {
                        attempt = null
                        tailnetAttempt = null
                        val current = mutable.value
                        mutable.value = ConnectionState(info = current.info, phase = LinkPhase.Idle, routes = current.routes,
                            selectedDevice = current.selectedDevice, deviceChoices = current.deviceChoices, routeTarget = current.routeTarget,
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

    private suspend fun checkedStatus(current: ConnectionState, json: JsonObject, requireConnected: Boolean = false, allowTransport: Boolean = false): ConnectionState {
        if (tailnetAttempt != null || (json.text("source") == "tailscale" && json.text("status") in listOf("media_pending", "media_authorized", "media_terminated"))) {
            try { return checkedTailnetStatus(current, json) }
            catch (error: Exception) {
                media?.stop()
                try { closeConnection() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* 保留原始校验错误和停止入口。 */ }
                throw error
            }
        }
        val mediaAuthorized = json.text("status") == "media_authorized"
        val connected = json.text("status") == "connected" || mediaAuthorized
        try {
            if (requireConnected && !connected && !(allowTransport && json.text("status") == "transport_ready")) throw InputFailure("invalid_response")
            val result = current.withStatus(json)
            if (mediaAuthorized && (attempt?.purpose != SessionPurpose.RemoteControl || result.mediaAuthorization?.role != attempt?.mediaRole))
                throw InputFailure("authorization_denied")
            if (connected && !mediaAuthorized && attempt?.purpose == SessionPurpose.RemoteControl) throw InputFailure("authorization_denied")
            if (!connected) {
                if (result.phase in listOf(LinkPhase.Idle, LinkPhase.Failed)) media?.stop()
                if (result.phase == LinkPhase.Idle) attempt = null
                return if (result.phase == LinkPhase.Failed) failed(result, InputFailure(result.notice?.code ?: "unavailable")) else result
            }
            val peer = result.authenticatedPeer ?: throw InputFailure("invalid_response")
            val context = attempt
            val device = context?.device ?: peer.device
            if ((context?.expectedSessionId != null && context.expectedSessionId != peer.sessionId) ||
                (context?.expectedProfileId != null && context.expectedProfileId != json.text("profile_id"))) throw InputFailure("source_mismatch")
            val pin = context?.expectedPublicKey ?: if (context?.replacesPublicKey == null) trust?.read(device) else null
            if ((context?.confirmedPublicKey != null && context.confirmedPublicKey != peer.publicKey) ||
                (pin != null && pin != peer.publicKey) ||
                (context?.device != null && (mediaAuthorized || (pin == null && context.replacesPublicKey == null)) && device.id != peer.deviceId)) {
                attempt = PeerAttempt(device, pin)
                throw InputFailure("identity_changed")
            }
            attempt = (context ?: PeerAttempt(device, pin)).copy(device = device, expectedPublicKey = pin,
                expectedSessionId = context?.expectedSessionId ?: if (mediaAuthorized) peer.sessionId else null,
                expectedProfileId = context?.expectedProfileId ?: if (mediaAuthorized) json.text("profile_id") else null)
            result.mediaAuthorization?.let { authorization ->
                if (authorization.expiresAt <= nowMillis() / 1000) throw InputFailure("session_expired")
                handoffMedia(current, authorization)
            }
            val remembered = trust?.read(device) == peer.publicKey
            return result.copy(authenticatedPeer = peer.copy(device = device, remembered = remembered,
                replacesPublicKey = context?.replacesPublicKey ?: pin),
                pairingConflict = null, repairConfirmation = false)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            // 数据不完整或身份不符时关闭原生会话，禁止留下无法核验的活动连接。
            if (connected || requireConnected) {
                media?.stop()
                try { closeConnection() } catch (cancelled: CancellationException) { throw cancelled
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
            mediaAuthorization = null, peerDeviceId = null, sessionId = null, activeRouteId = null, activeProfileId = null, activeSource = null, activePath = null, controlSessionId = null, authenticatedPeer = null, invite = null, address = null, expiresAt = null,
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
                    if (ticket == generation) mutable.value = result.copy(busy = false, activity = result.tailnetSession?.takeUnless { it.terminal }?.label)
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
