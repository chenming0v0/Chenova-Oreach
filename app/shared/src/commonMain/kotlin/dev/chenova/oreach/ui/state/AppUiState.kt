// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.state

import dev.chenova.oreach.engine.EngineBridge
import dev.chenova.oreach.ui.model.HostState
import dev.chenova.oreach.ui.model.IdentityInfo
import dev.chenova.oreach.ui.model.PairedDevice
import dev.chenova.oreach.ui.model.RouteOption
import dev.chenova.oreach.ui.model.ServerProfile
import dev.chenova.oreach.ui.model.SessionState
import dev.chenova.oreach.ui.model.TofuChallenge
import dev.chenova.oreach.ui.model.demoRoutes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI 状态容器。M1 骨架用 StateFlow + Compose 状态收集，
 * 不引 ViewModel（桌面端装配成本高、收益为零）。
 */
class AppUiState(private val engine: EngineBridge) {
    private val _session = MutableStateFlow<SessionState>(SessionState.Disconnected)
    val session: StateFlow<SessionState> = _session.asStateFlow()

    private val _devices = MutableStateFlow<List<PairedDevice>>(emptyList())
    val devices: StateFlow<List<PairedDevice>> = _devices.asStateFlow()

    private val _host = MutableStateFlow(HostState(enabled = false, deviceName = "此设备", listeningPort = null, lanBeaconActive = false))
    val host: StateFlow<HostState> = _host.asStateFlow()

    private val _servers = MutableStateFlow<List<ServerProfile>>(listOf(ServerProfile.Community()))
    val servers: StateFlow<List<ServerProfile>> = _servers.asStateFlow()

    private val _tofu = MutableStateFlow<TofuChallenge?>(null)
    val tofu: StateFlow<TofuChallenge?> = _tofu.asStateFlow()

    private val _identity = MutableStateFlow(IdentityInfo(deviceName = "此设备", fingerprint = "", hasSeedKey = false))
    val identity: StateFlow<IdentityInfo> = _identity.asStateFlow()

    private val _routes = MutableStateFlow(demoRoutes())
    val routes: StateFlow<List<RouteOption>> = _routes.asStateFlow()

    private val _selectedRouteId = MutableStateFlow("public-auto")
    val selectedRouteId: StateFlow<String> = _selectedRouteId.asStateFlow()

    /** 本机设备名修改（骨架期仅更新内存态）。 */
    fun updateDeviceName(name: String) {
        _identity.value = _identity.value.copy(deviceName = name)
        _host.value = _host.value.copy(deviceName = name)
    }

    /** 添加自建服务器（骨架期仅追加内存配置档）。 */
    fun addSelfHostedServer(label: String, url: String, username: String) {
        val profile = ServerProfile.SelfHosted(
            id = "self-${_servers.value.size}",
            label = label,
            url = url,
            username = username,
            fingerprint = null,
            fingerprintPending = true,
        )
        _servers.value = _servers.value + profile
    }

    /** 被控端开关的本地状态更新（引擎接入前保证 UI 可交互）。 */
    fun setHostEnabledLocal(enabled: Boolean) {
        _host.value = _host.value.copy(enabled = enabled)
    }

    /** 切换当前连接线路。 */
    fun selectRoute(route: RouteOption) {
        if (!route.available) return
        _selectedRouteId.value = route.id
        _routes.value = _routes.value.map { it.copy(selected = it.id == route.id) }
    }

    /** 当前选中的线路。 */
    fun selectedRoute(): RouteOption? =
        _routes.value.firstOrNull { it.id == _selectedRouteId.value } ?: _routes.value.firstOrNull()

    /** 从引擎刷新线路（M2 真实探测；v0 返回演示数据）。 */
    suspend fun refreshRoutes(deviceFingerprint: String) {
        val routes = engine.availableRoutes(deviceFingerprint)
        if (routes.isEmpty()) return
        val current = _selectedRouteId.value
        val next = routes.map { it.copy(selected = it.id == current) }
        _routes.value = next
        if (next.none { it.id == current }) {
            val fallback = next.firstOrNull { it.available } ?: next.first()
            _selectedRouteId.value = fallback.id
            _routes.value = next.map { it.copy(selected = it.id == fallback.id) }
        }
    }
}
