// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

private const val STATS_OPACITY_KEY = "ui-stats-opacity-percent"

/** 每个根入口只装配一次；生命周期任务与动作任务分别拥有可取消的scope。 */
class UiRuntime(
    private val engine: EnginePort,
    internal val secrets: SecretStore,
    parentScope: CoroutineScope,
    officialServer: ServerProfile? = null,
    localDevice: LocalDevice? = null,
    private val mediaPlatform: MediaPlatformPort? = null,
    internal val window: UiWindowActions = UiWindowActions.Unavailable,
    internal val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val storageDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : UiActions {
    private val owner = SupervisorJob()
    internal val scope = CoroutineScope(parentScope.coroutineContext + owner)
    val media = MediaStore(engine, scope, mediaPlatform)
    internal val protection = UiHostProtection(secrets) { media.state.value.authorization?.role == MediaRole.Host }
    val connections: ConnectionStore = ConnectionStore(engine, scope, secrets, storageDispatcher, nowMillis = clock, media = media,
        isLocalTarget = { device -> currentDeviceSnapshot().isLocalDevice(device) })
    val accounts = AccountStore(engine, secrets, scope, storageDispatcher, nowMillis = clock, officialServer = officialServer,
        localDevice = localDevice, sameAccountHost = mediaPlatform != null)
    val tunnels = TailscaleStore(engine, scope, clock)
    private var tailnetHost = TailnetHostStore(engine)
    private var automaticHostingEnabled = true
    private val joinedSessions = mutableMapOf<Pair<String, String>, Long>()
    val library = DeviceLibrary(secrets, scope)
    internal val localAssistIds = mutableMapOf<AssistOwner, String>()
    private val preferences = ThemePreferences(secrets)
    internal val accountGate = Mutex()
    internal val officialQrLogin = officialServer?.let { UiOfficialQrLogin(this) }
    internal val tunnelGate = Mutex()
    internal val connectionGate = Mutex()
    private val preferenceGate = Mutex()
    internal var sessionMode = UiSessionMode.Control
    internal var pendingConnection: UiPendingConnection? = null
    internal var deviceConnectionJob: Job? = null
    private var theme = ThemeMode.Dark
    private var preferenceError: String? = null
    private var observers: Job? = null
    private var disposed = false
    private val mutable = MutableStateFlow(UiSnapshot(nowMillis = clock()))
    override val state = mutable.asStateFlow()
    override val inputBarrier: MediaInputBarrier? get() = media.streamConfigurations.inputBarrier
    // 排队的按键可能晚于本机身份更新，实际发送时也应核验最新目标。
    internal val inputs = UiInputSender(engine, { currentDeviceSnapshot() }, media::stop, { inputBarrier })

    internal fun publish() {
        val actual = media.state.value
        val visible = if (sessionMode == UiSessionMode.View) actual.copy(viewOnly = true, platform = actual.platform.copy(inputEnabled = false)) else actual
        val account = accounts.state.value
        val link = connections.state.value
        localAssistIds.keys.retainAll(account.controls.values.map { it.assistOwner() }.toSet())
        pendingConnection = pendingConnection?.updatedForMedia(actual, link)
        val snapshot = UiSnapshot(account, link, tunnels.state.value,
            tailnetHost.state, visible, library.state.value, theme, sessionMode, clock(), preferenceError,
            pendingConnection = pendingConnection?.takeUnless { actual.authorization?.role == MediaRole.Client && !actual.stopping },
            hostProtection = protection.state.value, localAssistIds = localAssistIds.toMap())
        // 等待引擎时才收到本机身份，撤销本次请求，旧查询的结果不能再恢复串流页。
        if (pendingConnection?.let { snapshot.isLocalDevice(it.device) } == true) {
            pendingConnection = null
            deviceConnectionJob?.cancel()
            mutable.value = snapshot.copy(pendingConnection = null)
        } else mutable.value = snapshot
    }

    private fun recordPartner(device: SavedDevice, route: String?) {
        val record = device.partnerRecord()
        val snapshot = currentDeviceSnapshot()
        if (snapshot.matchesPartnerOwner(record) && !snapshot.isOwnedDevice(device) && !snapshot.isOwnedDevice(record)) {
            library.connected(record, clock(), route)
        }
    }

    fun start() {
        if (observers != null || disposed) return
        observers = scope.launch {
            launch { protection.load() }
            launch { protection.state.collect { publish() } }
            launch { connections.observe() }
            launch { media.observe() }
            launch { observeRemoteTailnetPath() }
            launch {
                accountOperation { accounts.load() }
                connections.state.first { it.info != null || it.notice != null }
                if (connections.state.value.info?.capabilities?.get("backend_api") == true) accountOperation { accounts.refreshAccounts() }
                if (tunnels.state.value.identityKnown) accounts.updateTailscale(tunnels.state.value.identity)
            }
            launch { engine.connectivityRestored.conflate().collect { recoverTailscale() } }
            launch { engine.connectivityRestored.conflate().collect {
                if (accounts.state.value.loaded && connections.state.value.info?.capabilities?.get("backend_api") == true)
                    accountOperation { accounts.refreshAccounts() }
            } }
            launch {
                // 首次初始化失败时，下次仍用平台配置的原身份目录重试。
                connections.state.first { it.info != null || it.notice != null }
                while (isActive) { recoverTailscale(); delay(5_000) }
            }
            launch { library.load().join() }
            launch {
                preferenceGate.withLock {
                    try { theme = withContext(Dispatchers.Default) { preferences.load() } }
                    catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { preferenceError = "无法读取外观偏好，当前使用深色。" }
                    publish()
                }
            }
            launch { accounts.state.collect { account ->
                connections.updateRoutes(account, tunnels.state.value)
                media.updateAccount(account)
                publish()
            } }
            launch { tunnels.state.collect { tunnel ->
                if (accounts.state.value.loaded && tunnel.identityKnown) accounts.updateTailscale(tunnel.identity)
                connections.updateRoutes(accounts.state.value, tunnel)
                publish()
            } }
            launch {
                // 登记与 TS 快照可能先后就绪。后台开始核实节点后只额外读一次快照。
                val first = state.first { it.tailscale.awaitingDeviceIds() && it.hostProfile() != null }.tailscale
                delay(800)
                tunnelOperation {
                    val current = tunnels.state.value
                    if (current.loginAt == first.loginAt && current.selfId == first.selfId &&
                        current.awaitingDeviceIds() && currentDeviceSnapshot().hostProfile() != null)
                        tunnels.refresh()
                }
            }
            launch {
                var recorded: String? = null
                connections.state.collect { value ->
                    val key = value.sessionId ?: value.activeRouteId
                    if (key != null && key != recorded && value.phase in listOf(LinkPhase.Connected, LinkPhase.TransportReady)) {
                        recorded = key
                        val device = value.authenticatedPeer?.device ?: value.peerDeviceId?.let { peer ->
                            val rawName = tunnels.state.value.peers.firstOrNull { it.id == peer }?.name
                            SavedDevice(peer, rawName?.let(::tailscaleDisplayName) ?: peer, TAILSCALE_IDENTITY)
                        }
                        device?.let { recordPartner(it, value.recentRouteName()) }
                    }
                    publish()
                }
            }

            launch { library.state.collect { publish() } }
            launch {
                var recorded: String? = null
                media.state.collect { value ->
                    val auth = value.authorization
                    if (value.phase == MediaPhase.Streaming && value.firstFrame && auth?.role == MediaRole.Client && recorded != auth.sessionId) {
                        val link = connections.state.value
                        link.authenticatedDeviceFor(auth)?.let { device ->
                            recorded = auth.sessionId
                            recordPartner(device, link.takeIf { it.activeRouteId == auth.routeId }?.recentRouteName())
                        }
                    }
                    publish()
                }
            }
            launch { while (isActive) { delay(60_000); if (connections.state.value.info?.capabilities?.get("backend_api") == true) accountOperation { accounts.refreshAccounts() } } }
            launch {
                var lastTickMillis = clock()
                var lastRecoveryMillis = lastTickMillis
                while (isActive) {
                    delay(5_000)
                    val currentMillis = clock()
                    val clockJumped = currentMillis - lastTickMillis > 30_000 || lastTickMillis - currentMillis > 30_000
                    lastTickMillis = currentMillis
                    accountOperation { accounts.expireIdentities() }
                    val account = accounts.state.value
                    val backendReady = connections.state.value.info?.capabilities?.get("backend_api") == true
                    if (backendReady && account.loaded && account.storedProfileIds.isNotEmpty() &&
                        (clockJumped || (currentMillis - lastRecoveryMillis >= 15_000 && account.needsBackgroundRecovery(currentMillis / 1000)))
                    ) {
                        lastRecoveryMillis = currentMillis
                        accountOperation { accounts.refreshAccounts() }
                    }
                    publish()
                }
            }
            launch {
                while (isActive) {
                    delay(4_000)
                    accountOperation { accounts.refreshControls() }
                    accounts.refreshDeviceStatusIfDue()
                }
            }
            launch {
                while (isActive) {
                    try { synchronizeSameAccountHosting() }
                    catch (_: InputFailure) { /* 会话状态可能在启动前到期，下一轮读取新快照。 */ }
                    delay(1_000)
                }
            }
        }
    }

    private fun TailscaleState.awaitingDeviceIds(): Boolean = ready && !busy && peers.any { peer ->
        peer.online && peer.sameAccount == true && hasNodeIdentity(peer) && !isSelfPeer(peer) && verifiedDeviceId(peer) == null
    }

    private suspend fun recoverTailscale() {
        if (engine.tailscaleConfigured || connections.state.value.info?.capabilities?.get("tailscale") == true)
            tunnelOperation { if (tunnels.state.value.initialized) tunnels.refresh() else tunnels.initialize() }
    }

    /** 通知停止立即禁止再次自动接入；返回界面或重新开启后台时恢复同一组观察任务。 */
    fun setAutomaticHostingEnabled(enabled: Boolean) {
        if (automaticHostingEnabled == enabled) return
        automaticHostingEnabled = enabled
        if (enabled) tailnetHost = TailnetHostStore(engine)
    }

    suspend fun stopAutomaticHostingAndAwait() {
        automaticHostingEnabled = false
        // 原生 disconnect 与此等待并发进行，已提交的 join 结束后才关闭最终监听。
        connectionGate.withLock { }
    }

    internal suspend fun synchronizeSameAccountHosting() {
        connectionGate.withLock {
            if (!automaticHostingEnabled) return@withLock
            tailnetHost.synchronize(tunnels.state.value.ready, media.available(MediaRole.Host))
            if (!automaticHostingEnabled || !media.available(MediaRole.Host) || media.state.value.retainsResources || !connections.state.value.canStart) return@withLock
            val now = clock() / 1000
            joinedSessions.entries.removeAll { it.value <= now }
            val account = accounts.state.value
            val incoming = account.controls.values.asSequence()
                .filter { profile -> profile.listeningAt(now) && account.routeAllowed(profile.profileId, now) }
                .flatMap { profile -> profile.sessions.asSequence().map { profile to it } }
                .firstOrNull { (profile, session) ->
                    session.target.deviceId == profile.deviceId && session.activeAt(now) &&
                        session.target.publicKey == connections.state.value.info?.publicKey &&
                        session.grant == SessionPurpose.RemoteControl.wire && session.wireVersion == "ornova/0.2" &&
                        (profile.profileId to session.id) !in joinedSessions
                }
            if (incoming != null) {
                val (profile, session) = incoming
                sessionMode = UiSessionMode.Control
                connections.joinSameAccount(profile, session)
                joinedSessions[profile.profileId to session.id] = session.expiresAt
            } else if (tunnels.state.value.ready && tailnetHost.state.listening) {
                tailnetHost.state.sessions.firstOrNull {
                    it.canDecide(now) && (TAILSCALE_IDENTITY to it.sessionId) !in joinedSessions
                }?.let { session ->
                    sessionMode = UiSessionMode.Control
                    connections.joinSameAccountTailnet(session)
                    joinedSessions[TAILSCALE_IDENTITY to session.sessionId] = requireNotNull(session.expiresAt)
                }
            }
        }
        publish()
    }

    internal suspend fun accountOperation(block: () -> Unit): UiResult = accountGate.withLock {
        accounts.state.first { !it.busy }
        block()
        val result = accounts.state.first { !it.busy }
        publish()
        result.notice?.let { UiResult.Unavailable(it.message) } ?: UiResult.Completed(result.message ?: "账号状态已更新")
    }

    internal suspend fun withProfile(id: String, block: () -> Unit): UiResult = accountGate.withLock {
        accounts.state.first { !it.busy }
        val profile = accounts.state.value.profiles.firstOrNull { it.id == id }
            ?: return@withLock UiResult.Unavailable("服务器配置不存在")
        accounts.select(profile)
        val selected = accounts.state.first { !it.busy }
        selected.notice?.let { return@withLock UiResult.Unavailable(it.message) }
        block()
        val result = accounts.state.first { !it.busy }
        publish()
        result.notice?.let { UiResult.Unavailable(it.message) } ?: UiResult.Completed(result.message ?: "账号状态已更新")
    }

    internal suspend fun tunnelOperation(block: () -> Unit): UiResult = tunnelGate.withLock {
        tunnels.state.first { !it.busy }
        block()
        val result = tunnels.state.first { !it.busy }
        publish()
        when {
            result.notice != null -> UiResult.Unavailable(result.notice.message)
            result.loginUrl != null -> UiResult.Accepted("请在浏览器完成 Tailscale 授权")
            result.reconnecting -> UiResult.Accepted("Tailscale 正在重连")
            else -> UiResult.Completed("Tailscale 状态已更新")
        }
    }

    internal suspend fun loadStatsOpacity(): Int? = preferenceGate.withLock {
        withContext(Dispatchers.Default) { secrets.read(STATS_OPACITY_KEY)?.toIntOrNull()?.takeIf { it in 0..100 } }
    }

    internal suspend fun saveStatsOpacity(percent: Int) = preferenceGate.withLock {
        withContext(Dispatchers.Default) { secrets.write(STATS_OPACITY_KEY, percent.toString()) }
    }

    internal suspend fun saveTheme(mode: ThemeMode): UiResult = preferenceGate.withLock {
        theme = mode
        try {
            withContext(Dispatchers.Default) { preferences.save(mode) }
            preferenceError = null
            UiResult.Completed("外观偏好已保存")
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { preferenceError = "当前外观已应用，但保存偏好失败。"; UiResult.Unavailable(preferenceError!!) }
        finally { publish() }
    }

    override suspend fun dispatch(action: UiAction): UiResult {
        if (disposed) return UiResult.Unavailable("界面已关闭")
        if (protection.active && !action.allowedDuringHostProtection())
            return UiResult.Unavailable(HOST_PROTECTION_MESSAGE, "host_protected")
        return try { execute(action).also { publish() } }
        catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { UiResult.Unavailable(noticeFor(error).message) }
    }

    /** 平台回收原生引擎前，等待已取消的账号操作和观察请求全部退出。 */
    suspend fun awaitDisposed() {
        check(disposed)
        owner.join()
    }

    /** 先停观察，取消所有旧操作；平台所有者负责异步interrupt/stop/join及失败重试。 */
    fun dispose() {
        if (disposed) return
        disposed = true
        observers?.cancel()
        // onUiDetached捕获当前所有者；包含尚未出现媒体授权的挂起connect。
        if (mediaPlatform != null) {
            media.detach()
            scope.cancel()
        } else {
            // 旧预览/无媒体平台仍须取消诊断或挂起连接；先向引擎发取消再结束store任务。
            observers?.cancel()
            scope.launch {
                try {
                    connections.disconnect()
                    withTimeout(20_000) { connections.state.first { !it.busy && it.phase != LinkPhase.Stopping } }
                } finally { scope.cancel() }
            }
        }
    }
}
