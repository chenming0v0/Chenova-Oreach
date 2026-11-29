// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.state

import dev.chenova.oreach.engine.EngineBridge
import dev.chenova.oreach.engine.AccountSessionInfo
import dev.chenova.oreach.engine.TailscaleStatusInfo
import dev.chenova.oreach.storage.PlatformStorage
import dev.chenova.oreach.ui.model.AccountState
import dev.chenova.oreach.ui.model.DeviceOs
import dev.chenova.oreach.ui.model.HostState
import dev.chenova.oreach.ui.model.IdentityInfo
import dev.chenova.oreach.ui.model.LoginAccount
import dev.chenova.oreach.ui.model.LoginKind
import dev.chenova.oreach.ui.model.PairedDevice
import dev.chenova.oreach.ui.model.RouteKind
import dev.chenova.oreach.ui.model.RouteOption
import dev.chenova.oreach.ui.model.ServerProfile
import dev.chenova.oreach.ui.model.SessionState
import dev.chenova.oreach.ui.model.TofuChallenge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * UI 状态容器。所有可变状态落盘到 `%APPDATA%/MoFo/ui-state.json`（桌面端）；
 * 设备来自引擎发现或真实最近连接，没有数据时保持空，不伪造设备/账号/延迟。
 */
class AppUiState(private val engine: EngineBridge) {
    private var persisted = UiStateCodec.load()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _session = MutableStateFlow<SessionState>(SessionState.Disconnected)
    val session: StateFlow<SessionState> = _session.asStateFlow()

    private val _devices = MutableStateFlow(mergeDevices(emptyList(), persisted.recentDevices))
    val devices: StateFlow<List<PairedDevice>> = _devices.asStateFlow()

    private val _host = MutableStateFlow(
        HostState(
            enabled = false,
            deviceName = persisted.deviceName,
            listeningPort = null,
            lanBeaconActive = false,
        ),
    )
    val host: StateFlow<HostState> = _host.asStateFlow()

    private val _servers = MutableStateFlow(buildServers(persisted))
    val servers: StateFlow<List<ServerProfile>> = _servers.asStateFlow()

    private val _tofu = MutableStateFlow<TofuChallenge?>(null)
    val tofu: StateFlow<TofuChallenge?> = _tofu.asStateFlow()

    private val _identity = MutableStateFlow(
        IdentityInfo(
            deviceName = persisted.deviceName,
            fingerprint = "",
            hasSeedKey = false,
        ),
    )
    val identity: StateFlow<IdentityInfo> = _identity.asStateFlow()

    private val _routes = MutableStateFlow(buildRoutes(persisted, _servers.value, _devices.value))
    val routes: StateFlow<List<RouteOption>> = _routes.asStateFlow()

    private val _selectedRouteId = MutableStateFlow(persisted.selectedRouteId ?: "public")
    val selectedRouteId: StateFlow<String> = _selectedRouteId.asStateFlow()

    private val _tailscale = MutableStateFlow(engine.tailscaleStatus())
    val tailscale: StateFlow<TailscaleStatusInfo> = _tailscale.asStateFlow()

    private val _account = MutableStateFlow(
        buildAccountState(
            _servers.value,
            persisted.preferredLogin,
            engine.currentAccount(),
            _tailscale.value,
        ),
    )
    val account: StateFlow<AccountState> = _account.asStateFlow()

    init {
        ensureValidSelection()
        scope.launch { refreshLatencies() }
    }

    /** 当前主账号（按优先级或用户偏好）。 */
    fun primaryAccount() = _account.value.primaryAccount()

    /** 设置主账号显示偏好；null 表示默认 官方 > 自建 > Tailscale。 */
    fun setPreferredLogin(kind: LoginKind?) {
        persisted = persisted.copy(preferredLogin = kind)
        _account.value = _account.value.copy(preferredKind = kind)
        UiStateCodec.save(persisted)
    }

    /** 本机设备名修改（落盘并同步引擎）。 */
    fun updateDeviceName(name: String) {
        persisted = persisted.copy(deviceName = name)
        _identity.value = _identity.value.copy(deviceName = name)
        _host.value = _host.value.copy(deviceName = name)
        UiStateCodec.save(persisted)
        scope.launch { runCatching { engine.setDeviceName(name) } }
    }

    /** 登录/注册后端账号，成功后刷新账号与线路状态。 */
    suspend fun login(
        kind: LoginKind,
        backendUrl: String,
        username: String,
        password: String,
        register: Boolean = false,
        certFingerprint: String? = null,
    ): Result<Unit> {
        engine.configureBackend(backendUrl, certFingerprint).onFailure {
            return Result.failure(it)
        }
        val result = engine.loginAccount(backendUrl, username, password, kind, register)
        result.onSuccess {
            refreshAccount()
            refreshLatencies()
        }
        return result.map { }
    }

    /** 退出账号。 */
    fun logout() {
        engine.logoutAccount()
        refreshAccount()
    }

    /** 登录 Tailscale（启动进程内 tailnet 节点）。 */
    suspend fun loginTailscale(authKey: String): Result<Unit> {
        val result = engine.loginTailscale(authKey)
        result.onSuccess {
            persisted = persisted.copy(tailscaleAuthKey = authKey)
            UiStateCodec.save(persisted)
            refreshAccount()
        }
        return result.map { }
    }

    /** 从引擎同步账号与 Tailscale 状态。 */
    fun refreshAccount() {
        _tailscale.value = engine.tailscaleStatus()
        _account.value = buildAccountState(
            _servers.value,
            persisted.preferredLogin,
            engine.currentAccount(),
            _tailscale.value,
        )
        refreshDerived()
    }

    /** 实测各线路延迟（失败保持 null → UI 显示 —）。 */
    suspend fun refreshLatencies() {
        val measured = _routes.value.map { route ->
            val target = route.endpoint ?: when (route.kind) {
                RouteKind.PUBLIC -> engine.currentAccount()
                    ?.takeIf { it.kind == LoginKind.OFFICIAL }
                    ?.backendUrl
                RouteKind.SELF_HOSTED -> route.subtitle.takeIf { it.startsWith("http") }
                else -> null
            }
            val latency = target?.let { engine.measureLatency(it) }
            route.copy(latencyMs = latency?.toInt() ?: route.latencyMs)
        }
        _routes.value = measured
    }

    /** 添加自建服务器配置档并落盘。 */
    fun addSelfHostedServer(
        label: String,
        url: String,
        username: String,
        fingerprint: String? = null,
    ): String {
        val id = "self-${persisted.servers.size + 1}-${label.hashCode().toUInt()}"
        val stored = StoredServer(
            id = id,
            label = label,
            url = url,
            username = username,
            fingerprint = fingerprint,
        )
        persisted = persisted.copy(servers = persisted.servers + stored)
        _servers.value = buildServers(persisted)
        refreshDerived()
        UiStateCodec.save(persisted)
        return id
    }

    /** 删除自建服务器。 */
    fun removeSelfHostedServer(id: String) {
        persisted = persisted.copy(servers = persisted.servers.filterNot { it.id == id })
        _servers.value = buildServers(persisted)
        refreshDerived()
        UiStateCodec.save(persisted)
    }

    /** 设为默认服务器（影响线路排序与展示）。 */
    fun setDefaultServer(id: String) {
        persisted = persisted.copy(defaultServerId = id)
        _servers.value = buildServers(persisted)
        refreshDerived()
        UiStateCodec.save(persisted)
    }

    /** 记录一次真实成功连接，供“最近连接”展示。 */
    fun recordConnection(host: String, name: String, fingerprint: String) {
        val entry = StoredRecentDevice(
            host = host,
            name = name.ifBlank { host },
            fingerprint = fingerprint,
            lastConnectedAt = PlatformStorage.nowEpochMs(),
            os = DeviceOs.WINDOWS.name,
        )
        val next = (listOf(entry) + persisted.recentDevices)
            .distinctBy { it.fingerprint.ifBlank { it.host } }
            .take(20)
        persisted = persisted.copy(recentDevices = next)
        _devices.value = mergeDevices(_devices.value.filter { it.online }, next)
        refreshDerived()
        UiStateCodec.save(persisted)
    }

    /** 被控端开关的本地状态（真实启停由 HostBridge 驱动）。 */
    fun setHostEnabledLocal(enabled: Boolean) {
        _host.value = _host.value.copy(enabled = enabled)
    }

    /** 切换当前连接线路并落盘。 */
    fun selectRoute(route: RouteOption) {
        if (!route.available) return
        _selectedRouteId.value = route.id
        _routes.value = _routes.value.map { it.copy(selected = it.id == route.id) }
        persisted = persisted.copy(selectedRouteId = route.id)
        UiStateCodec.save(persisted)
    }

    /** 当前选中的线路。 */
    fun selectedRoute(): RouteOption? =
        _routes.value.firstOrNull { it.id == _selectedRouteId.value } ?: _routes.value.firstOrNull()

    /** 从引擎刷新局域网设备（空结果表示确实没发现，不注入假设备）。 */
    suspend fun refreshDevices() {
        val discovered = runCatching { engine.discoveredDevices() }.getOrDefault(emptyList())
        val online = discovered.map { it.copy(online = true) }
        _devices.value = mergeDevices(online, persisted.recentDevices)
        refreshDerived()
    }

    /** 重算线路与账号（服务器/设备变化后调用）。 */
    fun refreshDerived() {
        _routes.value = buildRoutes(persisted, _servers.value, _devices.value)
        _account.value = buildAccountState(
            _servers.value,
            persisted.preferredLogin,
            engine.currentAccount(),
            _tailscale.value,
        )
        ensureValidSelection()
    }

    private fun ensureValidSelection() {
        val current = _selectedRouteId.value
        val available = _routes.value.filter { it.available }
        val target = available.firstOrNull { it.id == current } ?: available.firstOrNull()
        if (target != null) {
            _selectedRouteId.value = target.id
            _routes.value = _routes.value.map { it.copy(selected = it.id == target.id) }
        }
    }

    private fun buildServers(state: PersistedUiState): List<ServerProfile> =
        listOf(ServerProfile.Community()) +
            state.servers.map {
                ServerProfile.SelfHosted(
                    id = it.id,
                    label = it.label,
                    url = it.url,
                    username = it.username,
                    fingerprint = it.fingerprint,
                    fingerprintPending = it.fingerprint.isNullOrBlank(),
                )
            }

    private fun buildAccountState(
        servers: List<ServerProfile>,
        preferred: LoginKind?,
        session: AccountSessionInfo?,
        tailscale: TailscaleStatusInfo,
    ): AccountState {
        val firstSelf = servers.filterIsInstance<ServerProfile.SelfHosted>().firstOrNull()
        val official = session?.takeIf { it.kind == LoginKind.OFFICIAL }
        val self = session?.takeIf { it.kind == LoginKind.SELF_HOSTED }
        val accounts = buildList {
            add(
                LoginAccount(
                    kind = LoginKind.OFFICIAL,
                    displayName = official?.name ?: "未登录",
                    serverName = "MoFo 公益服务器",
                    loggedIn = official != null,
                ),
            )
            if (firstSelf != null) {
                add(
                    LoginAccount(
                        kind = LoginKind.SELF_HOSTED,
                        displayName = self?.name ?: "未登录",
                        serverName = firstSelf.label,
                        maskedPassword = if (self != null) "••••••" else null,
                        loggedIn = self != null,
                    ),
                )
            }
            add(
                LoginAccount(
                    kind = LoginKind.TAILSCALE,
                    displayName = if (tailscale.configured) {
                        tailscale.tailnetIp ?: "tailnet 已配置"
                    } else {
                        "未登录"
                    },
                    serverName = tailscale.tailnetIp,
                    loggedIn = tailscale.configured,
                ),
            )
        }
        return AccountState(accounts = accounts, preferredKind = preferred)
    }

    private fun buildRoutes(
        state: PersistedUiState,
        servers: List<ServerProfile>,
        devices: List<PairedDevice>,
    ): List<RouteOption> {
        val routes = mutableListOf(
            RouteOption(
                id = "public",
                kind = RouteKind.PUBLIC,
                name = "MoFo 公益",
                subtitle = "公益后端（地址待配置）",
                latencyMs = null,
                endpoint = null,
            ),
        )
        servers.filterIsInstance<ServerProfile.SelfHosted>().forEach { server ->
            routes += RouteOption(
                id = server.id,
                kind = RouteKind.SELF_HOSTED,
                name = server.label,
                subtitle = server.url,
                latencyMs = null,
                endpoint = server.url,
            )
        }
        val tailscale = _tailscale.value
        if (tailscale.configured) {
            routes += RouteOption(
                id = "tailscale",
                kind = RouteKind.TAILSCALE,
                name = "Tailscale 直连",
                subtitle = tailscale.tailnetIp ?: "tailnet 已配置",
                latencyMs = null,
                endpoint = null,
            )
        }
        val onlineCount = devices.count { it.online }
        if (onlineCount > 0) {
            routes += RouteOption(
                id = "lan",
                kind = RouteKind.LAN,
                name = "局域网直连",
                subtitle = "自动发现 $onlineCount 台在线设备",
                latencyMs = null,
                endpoint = null,
            )
        }
        val selected = state.selectedRouteId ?: "public"
        return routes.map { it.copy(selected = it.id == selected) }
    }

    private fun mergeDevices(
        online: List<PairedDevice>,
        recent: List<StoredRecentDevice>,
    ): List<PairedDevice> {
        val onlineKeys = online.map { it.fingerprint.ifBlank { it.id } }.toSet()
        val offline = recent
            .filterNot { it.fingerprint in onlineKeys || it.host in onlineKeys }
            .map {
                PairedDevice(
                    id = "recent-${it.fingerprint.ifBlank { it.host }}",
                    name = it.name,
                    fingerprint = it.fingerprint,
                    lastSeenEpochMs = it.lastConnectedAt,
                    viaTailnet = false,
                    lastServerId = null,
                    online = false,
                    os = runCatching { DeviceOs.valueOf(it.os) }.getOrDefault(DeviceOs.WINDOWS),
                )
            }
        return online + offline
    }
}
