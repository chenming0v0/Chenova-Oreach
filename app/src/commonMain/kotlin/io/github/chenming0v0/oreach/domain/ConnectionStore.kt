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
    private val media: MediaStore? = null,
    private val isLocalTarget: (SavedDevice) -> Boolean = { false }) {
    private val discovery = RouteDiscovery(engine) { isLocal(it) }
    private var routeOrigin: ControlRouteOrigin? = null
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
    internal var generation = 0
        private set
    private var targetGeneration = 0
    private var tailnetAttempt: TailnetMediaAttempt? = null

    private fun isLocal(device: SavedDevice, info: EngineInfo? = mutable.value.info) =
        accountContext.isLocalTarget(device, info, tailscaleContext) || isLocalTarget(device)

    private fun requireRemote(device: SavedDevice, info: EngineInfo? = mutable.value.info) {
        if (isLocal(device, info)) throw InputFailure("self_target")
    }

    private fun TailnetMediaSession.requireRemotePeer() {
        if (identity != null && identity.localIp == identity.peerIp) throw InputFailure("self_target")
        requireRemote(SavedDevice(peerId, peerName, TAILSCALE_IDENTITY))
    }

    suspend fun observe() {
        refresh()
        while (true) {
            delay(2_000)
            if (!mutable.value.busy && mutable.value.info == null) refresh()
            else if (!mutable.value.busy) refreshStatus()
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
            val rawStatus = status.text("status")
            val activity = connectingActivity(rawStatus)
            if (ticket == generation && mutable.value.phase == LinkPhase.Connecting && activity != null) {
                mutable.value = mutable.value.copy(activity = activity, controlSessionId = status.text("control_session_id"))
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { /* 连接请求负责报告最终错误。 */ }
    }

    fun updateRoutes(account: AccountState, tailscale: TailscaleState = tailscaleContext) {
        val profileId = attempt?.expectedProfileId ?: attempt?.device?.profileId
        val previous = accountContext.controls[profileId]
        val switchedNode = tailscaleContext.selfId != tailscale.selfId || tailscaleContext.loginAt != tailscale.loginAt
        accountContext = account
        tailscaleContext = tailscale
        val current = mutable.value
        val routes = if (current.routeTarget == null) availableRoutes(account, current.info)
        else current.routes.routes.map { route ->
            val valid = when (route.source) {
                RouteSource.Official, RouteSource.SelfHosted -> route.profileId?.let { account.controls[it] }?.usableAt(nowMillis() / 1000) == true &&
                    account.routeAllowed(route.profileId, nowMillis() / 1000)
                RouteSource.Tailscale -> tailscale.ready
                RouteSource.Direct -> true
            }
            when {
                valid -> route.copy(sourceUnavailableReason = null)
                route.source == RouteSource.Tailscale && tailscale.reconnecting -> route.copy(sourceUnavailableReason = "Tailscale 正在重连")
                route.source == RouteSource.Official && account.officialStatus != null -> route.copy(sourceUnavailableReason = account.officialStatus)
                else -> route.copy(available = false, sourceUnavailableReason = null, reason = "来源暂不可用，请刷新线路")
            }
        }
        mutable.value = current.copy(routes = current.routes.copy(routes = routes))
        // 新快照可能在拨号后才确认节点为本机，立即停止已在准备或运行的媒体。
        val tailnet = tailnetAttempt?.takeIf { it.view?.terminal != true }
        val peer = tailnet?.let { SavedDevice(it.peerId, it.peerId, TAILSCALE_IDENTITY) }
            ?: attempt?.takeIf { it.purpose == SessionPurpose.RemoteControl }?.device
        if ((tailnet != null && (!tailscale.loggedIn || switchedNode)) || (peer != null && isLocal(peer))) {
            disconnect()
            return
        }
        if (attempt?.purpose == SessionPurpose.RemoteControl && profileId != null) {
            val registration = account.controls[profileId]
            val now = nowMillis() / 1000
            if (registration == null || !registration.usableAt(now) || previous?.sameRegistration(registration) == false ||
                (peer?.ownerAccount != null && (peer.ownerAccount != registration.accountId || peer.ownerInstance != registration.instanceId)) ||
                account.identities.none { it.id == profileId && it.accountId == registration.accountId && it.rememberedAt(now) }) disconnect()
        }
    }

    fun selectRoute(id: String?) {
        mutable.value = mutable.value.copy(routes = mutable.value.routes.choose(id, nowMillis()))
    }

    fun invalidateRoutes() {
        routeGeneration++
        routeOrigin = null
        mutable.value = mutable.value.copy(routeTarget = null, routesBusy = false, routeNotice = null,
            routes = mutable.value.routes.copy(routes = availableRoutes(accountContext, mutable.value.info)))
        clearTargetLatency()
    }

    fun discoverRoutes(target: String, port: String = "", network: String = "udp", invite: String = "",
        purpose: SessionPurpose = SessionPurpose.Diagnostic) {
        if (mutable.value.routesBusy) return
        val ticket = ++routeGeneration
        routeOrigin = null
        val id = target.trim()
        val accounts = accountContext
        val ts = tailscaleContext
        val selected = mutable.value.selectedDevice?.takeIf { it.id == id }
        mutable.value = mutable.value.copy(routesBusy = true, routeNotice = null, routeTarget = id, purpose = purpose,
            routes = mutable.value.routes.copy(routes = emptyList()))
        scope.launch {
            try {
                if (ticket != routeGeneration) return@launch
                val portNumber = port.trim().takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: throw InputFailure("invalid_input") }
                val routes = discovery.discover(id, accounts, ts, portNumber, network, invite, purpose, selected, mutable.value.info)
                if (ticket == routeGeneration) {
                    if (purpose == SessionPurpose.RemoteControl) {
                        requireRemote(selected ?: SavedDevice(id, id))
                        selected?.requireRouteOwner(accountContext)
                        routeOrigin = ControlRouteOrigin(accounts, ts, id, portNumber)
                    }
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
        val source = if (route.source == RouteSource.Tailscale) TAILSCALE_IDENTITY else route.profileId
        // 保留该来源的账号与服务实例。诊断可另选线路，仍按实际线路读取对端信任记录。
        val device = selected?.takeIf { it.profileId == source } ?: SavedDevice(id, selected?.name ?: route.name, source)
        if (isLocal(device)) {
            mutable.value = mutable.value.copy(notice = noticeForCode("self_target")); return
        }
        if (purpose == SessionPurpose.RemoteControl && selected?.profileId != null && selected.profileId != source) {
            mutable.value = mutable.value.copy(notice = noticeForCode("source_mismatch")); return
        }
        val origin = routeOrigin
        val routeTicket = routeGeneration
        clearTargetLatency()
        runOperation("正在通过所选线路请求连接", LinkPhase.Connecting) {
            val context = if (route.source == RouteSource.Tailscale) PeerAttempt(null, null).also { attempt = null } else prepareAttempt(device)
            // 等待互斥锁和读取信任记录均可挂起。发出请求前使用当前身份和原选中的线路再次核对。
            requireRemote(device)
            if (purpose == SessionPurpose.RemoteControl) {
                if (origin == null) throw InputFailure("source_mismatch")
                origin.requireCurrent(device, accountContext, tailscaleContext, nowMillis() / 1000)
            }
            val latest = mutable.value
            if (routeTicket != routeGeneration || latest.routeTarget != id || latest.routes.effective(id, nowMillis())?.id != route.id)
                throw InputFailure(if (route.usableAt(nowMillis())) "route_unavailable" else "route_expired")
            tailnetAttempt = if (route.source == RouteSource.Tailscale && purpose == SessionPurpose.RemoteControl)
                TailnetMediaAttempt(route.id, id, MediaRole.Client) else null
            if (tailnetAttempt != null) mutable.value = mutable.value.copy(tailnetSession = null, routes = mutable.value.routes.copy(
                routes = mutable.value.routes.routes.map { if (it.id == route.id) it.copy(available = false, reason = "本次线路已消费，请刷新并重新确认") else it }))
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

    suspend fun disableAssistance(profile: ControlProfile) {
        val result = call("control_plane", buildJsonObject {
            put("op", "issue_assist_code")
            put("profile_id", profile.profileId)
            put("expected_identity", profile.assistIdentity())
            put("disable", true)
        })
        if (!result.flag("disabled")) throw InputFailure("invalid_response")
    }

    suspend fun issueAssistCode(profile: ControlProfile, custom: String? = null, customOnly: Boolean = false): AssistCode {
        if ((customOnly && custom == null) || (custom != null && !validCustomCode(custom))) throw InputFailure("invalid_input")
        val reply = call("control_plane", buildJsonObject {
            put("op", "issue_assist_code")
            put("profile_id", profile.profileId)
            put("expected_identity", profile.assistIdentity())
            if (custom != null) {
                put("custom_code", custom)
                put("custom_only", customOnly)
            }
        })
        val code = reply.requiredText("verification_code")
        val expires = reply.integer("expires_at") ?: throw InputFailure("invalid_response")
        if (!Regex("[0-9A-Z]{10}").matches(code) || expires <= nowMillis() / 1000) throw InputFailure("invalid_response")
        val id = reply.text("assist_id")?.takeIf { it.matches(Regex("[0-9]{9}")) } ?: throw InputFailure("assistance_unavailable")
        return AssistCode(if (customOnly) requireNotNull(custom) else code, expires, id, custom, customOnly)
    }

    private fun ControlProfile.assistIdentity() = buildJsonObject {
        put("account_id", accountId)
        put("device_id", deviceId)
        put("instance_id", instanceId)
    }

    private fun ControlProfile.assistTarget(id: String) = SavedDevice(id, id, profileId, assistId = id,
        ownerAccount = accountId, ownerInstance = instanceId)

    suspend fun verifyAssistCode(profile: ControlProfile, id: String, code: String) {
        requireRemote(profile.assistTarget(id))
        val reply = call("control_plane", buildJsonObject {
            put("op", "verify_assist_code")
            put("profile_id", profile.profileId)
            put("expected_identity", profile.assistIdentity())
            put("target_assist_id", id)
            put("target_device_code", code)
        })
        if (!reply.flag("verified")) throw InputFailure("invalid_response")
    }

    internal fun assist(profile: ControlProfile, assistId: String, deviceCode: String, routeProfileId: String? = null) {
        selectDevice(null)
        runOperation("正在连接伙伴设备", LinkPhase.Connecting) {
            requireRemote(profile.assistTarget(assistId))
            tailnetAttempt = null
            attempt = PeerAttempt(null, null, expectedProfileId = profile.profileId,
                purpose = SessionPurpose.RemoteControl, mediaRole = MediaRole.Client, temporary = true)
            mutable.value = mutable.value.copy(purpose = SessionPurpose.RemoteControl, activeProfileId = profile.profileId)
            val reply = try {
                call("control_plane", buildJsonObject {
                    put("op", "assist"); put("profile_id", profile.profileId)
                    put("expected_identity", profile.assistIdentity())
                    put("target_assist_id", assistId); put("target_device_code", deviceCode)
                    put("idempotency_key", decisionKey()); routeProfileId?.let { put("route_profile_id", it) }
                })
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                closeConnection()
                attempt = null
                return@runOperation failed(mutable.value, error).copy(phase = LinkPhase.Idle)
            }
            coroutineContext.ensureActive()
            val peer = SavedDevice(reply.requiredText("peer_device_id"), assistId, profile.profileId, assistId = assistId,
                ownerAccount = profile.accountId, ownerInstance = profile.instanceId)
            attempt = requireNotNull(attempt).copy(device = peer)
            checkedStatus(mutable.value.copy(selectedDevice = peer), reply, requireConnected = true)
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
            identityConflict = null)
    }

    fun selectDeviceId(id: String, candidates: List<SavedDevice>) {
        if (mutable.value.busy) return
        val matches = candidates.filter { it.id == id }.distinctBy { it.trustKey }
        selectDevice(matches.singleOrNull() ?: id.takeIf { it.isNotBlank() }?.let { SavedDevice(it, it) })
        if (matches.size > 1) mutable.value = mutable.value.copy(selectedDevice = null, deviceChoices = matches)
    }

    private suspend fun prepareAttempt(device: SavedDevice?): PeerAttempt {
        tailnetAttempt = null
        mutable.value = mutable.value.copy(tailnetSession = null)
        val pin = device?.let { trust?.read(it) }
        return PeerAttempt(device, pin).also { attempt = it }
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
        if (device != null && isLocal(device)) {
            mutable.value = mutable.value.copy(notice = noticeForCode("self_target")); return
        }
        val selection = mutable.value.routes
        val payload = try { invitationPayload(invite, selection) } catch (error: Exception) {
            mutable.value = mutable.value.copy(notice = noticeFor(error))
            return
        }
        clearTargetLatency()
        runOperation("正在验证邀请并完成加密握手", LinkPhase.Connecting) {
            val context = prepareAttempt(device)
            if (device != null) requireRemote(device)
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
        val device = SavedDevice(session.initiator.deviceId, session.initiator.deviceId, profile.profileId,
            ownerAccount = profile.accountId, ownerInstance = profile.instanceId)
        requireRemote(device)
        if (purpose == SessionPurpose.RemoteControl) media?.prepareNextStart()
        runOperation("正在建立设备连接", LinkPhase.Connecting) {
            val context = prepareAttempt(device)
            requireRemote(device)
            if (context.expectedPublicKey != null && context.expectedPublicKey != session.initiator.publicKey) throw InputFailure("identity_changed")
            // 本次明确确认的公钥也约束随后 status 报告的认证身份。
            attempt = context.copy(temporary = session.assisted, confirmedPublicKey = session.initiator.publicKey, expectedSessionId = session.id, expectedProfileId = profile.profileId,
                purpose = purpose, mediaRole = if (purpose == SessionPurpose.RemoteControl) MediaRole.Host else null)
            val payload = if (automatic) buildJsonObject {
                put("op", "join_same_account"); put("profile_id", session.profileId); put("session_id", session.id)
                put("expected_revision", session.revision); put("expected_peer_public_key", session.initiator.publicKey)
            } else approvalPayload(session, decisionKey())
            val reply = try { call("control_plane", payload) } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // 同账号自动接入在直连超时后若引擎已回到 idle，立即复位以便及时接管对端的继任中继会话。
                if (automatic && error is InputFailure && error.code in AUTO_JOIN_TRANSIENT_ERRORS) {
                    val status = try { call("status") } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { null }
                    if (status?.text("status") == "idle") {
                        attempt = null
                        return@runOperation mutable.value.copy(
                            phase = LinkPhase.Idle, busy = false, activity = null, notice = null,
                            mediaAuthorization = null, controlSessionId = null,
                            activeProfileId = null, activeRouteName = null,
                        )
                    }
                }
                throw error
            }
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

    internal fun tailnetHostNotice() = mutable.value.tailnetHostNotice(tailscaleContext.ready,
        media?.platformState ?: MediaPlatformState(), media?.state?.value?.retainsResources == true)

    fun canApproveTailnet() = tailnetHostNotice() == null

    internal fun joinSameAccountTailnet(session: TailnetMediaSession) = attachTailnet(session, automatic = true)

    internal fun acceptTailnet(session: TailnetMediaSession) = attachTailnet(session, automatic = false)

    private fun attachTailnet(session: TailnetMediaSession, automatic: Boolean) {
        val ready = if (automatic) tailscaleContext.ready && mutable.value.canStart &&
            media?.available(MediaRole.Host) == true && !media.state.value.retainsResources else canApproveTailnet()
        if (!ready || !session.canDecide(nowMillis() / 1000)) throw InputFailure("permission_denied")
        session.requireRemotePeer()
        media?.prepareNextStart()
        runOperation("正在建立 Tailscale 连接", LinkPhase.Connecting) {
            session.requireRemotePeer()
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
        if (!view.terminal) view.requireRemotePeer()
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

    fun disconnect() {
        media?.stop()
        if (mutable.value.phase == LinkPhase.Stopping) return
        val previous = operation
        val ticket = ++generation
        mutable.value = mutable.value.copy(
            busy = true, phase = LinkPhase.Stopping, activity = "正在关闭连接与监听", notice = null,
            invite = null, rttMs = null, latency = null, probeReply = null, authenticatedPeer = null,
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
                            identityConflict = current.identityConflict)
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
            // 无预期目标的直连邀请和协助请求，只有握手后才能取得对端真实设备 ID。
            if (peer.deviceId == current.info?.deviceId) throw InputFailure("self_target")
            requireRemote(device, current.info)
            if ((context?.expectedSessionId != null && context.expectedSessionId != peer.sessionId) ||
                (context?.expectedProfileId != null && context.expectedProfileId != json.text("profile_id"))) throw InputFailure("source_mismatch")
            val pin = context?.expectedPublicKey ?: trust?.read(device)
            if ((context?.confirmedPublicKey != null && context.confirmedPublicKey != peer.publicKey) ||
                (pin != null && pin != peer.publicKey) ||
                (context?.device != null && device.id != peer.deviceId)) {
                attempt = PeerAttempt(device, pin)
                throw InputFailure("identity_changed")
            }
            if (result.mediaAuthorization?.let { it.expiresAt <= nowMillis() / 1000 } == true) throw InputFailure("session_expired")
            val authenticated = peer.copy(device = device)
            if (pin == null && context?.temporary != true) trust?.remember(authenticated)
            attempt = (context ?: PeerAttempt(device, pin)).copy(device = device, expectedPublicKey = peer.publicKey,
                expectedSessionId = context?.expectedSessionId ?: if (mediaAuthorized) peer.sessionId else null,
                expectedProfileId = context?.expectedProfileId ?: if (mediaAuthorized) json.text("profile_id") else null)
            result.mediaAuthorization?.let {
                requireRemote(device)
                handoffMedia(current, it)
            }
            return result.copy(authenticatedPeer = authenticated.copy(remembered = trust != null && context?.temporary != true), identityConflict = null)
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
            IdentityConflict(context.device, context.expectedPublicKey) else current.identityConflict
        return current.copy(phase = LinkPhase.Failed, busy = false, activity = null, notice = notice,
            mediaAuthorization = null, peerDeviceId = null, sessionId = null, activeRouteId = null, activeProfileId = null, activeSource = null, activePath = null, controlSessionId = null, authenticatedPeer = null, invite = null, address = null, expiresAt = null,
            rttMs = null, latency = null, probeReply = null, identityConflict = conflict,
            selectedDevice = conflict?.device ?: current.selectedDevice)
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

private val AUTO_JOIN_TRANSIENT_ERRORS = setOf("timeout", "punch_timeout", "handshake_timeout", "unavailable", "io")
