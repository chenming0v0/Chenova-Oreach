// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.desktop.engine

import dev.chenova.oreach.engine.EngineBridge
import dev.chenova.oreach.engine.AccountSessionInfo
import dev.chenova.oreach.engine.TailscaleStatusInfo
import dev.chenova.oreach.ui.model.DeviceOs
import dev.chenova.oreach.ui.model.HostState
import dev.chenova.oreach.ui.model.LoginKind
import dev.chenova.oreach.ui.model.PairedDevice
import dev.chenova.oreach.ui.model.RouteOption
import dev.chenova.oreach.ui.model.SessionState
import dev.chenova.oreach.ui.model.FailureReason
import dev.chenova.oreach.storage.PlatformStorage
import dev.chenova.oreach.ui.state.UiStateCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import uniffi.mofo_engine.DeviceInfo
import uniffi.mofo_engine.EngineConfig
import uniffi.mofo_engine.EngineStatus
import uniffi.mofo_engine.MofoEngine

/**
 * 桌面端真实引擎桥：设备发现、Ornova 会话连接、被控端监听。
 * 引擎缺失时保持 Noop 行为（[isAvailable] = false），UI 显示降级提示。
 */
class DesktopEngineBridge : EngineBridge {
    override val isAvailable: Boolean = EngineLoader.isEngineAvailable()

    private val engine: MofoEngine? = if (isAvailable) {
        runCatching {
            val persisted = UiStateCodec.load()
            val defaultServer = persisted.servers
                .firstOrNull { it.id == persisted.defaultServerId }
            MofoEngine().apply {
                init(
                    EngineConfig(
                        deviceName = persisted.deviceName,
                        backendUrl = defaultServer?.url,
                        tailscaleAuthKey = persisted.tailscaleAuthKey,
                        keyPath = null,
                        serverCertFingerprint = defaultServer?.fingerprint,
                    ),
                )
            }
        }.getOrNull()
    } else {
        null
    }

    private var sessionId: String? = null
    private var discoveryStarted = false

    private val _session = MutableStateFlow<SessionState>(SessionState.Disconnected)
    override val session: StateFlow<SessionState> = _session.asStateFlow()

    private val _host = MutableStateFlow(
        HostState(enabled = false, deviceName = "此设备", listeningPort = null, lanBeaconActive = false),
    )
    override val host: StateFlow<HostState> = _host.asStateFlow()

    override suspend fun connect(deviceFingerprint: String, serverId: String): SessionState =
        withContext(Dispatchers.IO) {
            val target = engine ?: return@withContext fail("引擎未加载")
            _session.value = SessionState.Discovering(serverId)
            runCatching {
                startDiscoveryIfNeeded(target)
                val id = target.connect(deviceFingerprint)
                sessionId = id
                val status = target.status()
                val peer = (status as? EngineStatus.Connected)?.peer ?: deviceFingerprint
                SessionState.Connected(
                    peerName = deviceNameOf(deviceFingerprint) ?: peer,
                    peerFingerprint = deviceFingerprint,
                    latencyMs = -1,
                    sinceEpochMs = PlatformStorage.nowEpochMs(),
                )
            }.getOrElse { error ->
                fail(error.message ?: "连接失败")
            }.also { _session.value = it }
        }

    override fun disconnect() {
        val id = sessionId ?: return
        sessionId = null
        runCatching { engine?.disconnect(id) }
        _session.value = SessionState.Disconnected
    }

    override suspend fun setHostEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        val target = engine ?: return@withContext
        if (enabled) {
            startDiscoveryIfNeeded(target)
            runCatching { target.startHost() }
                .onSuccess {
                    _host.value = _host.value.copy(
                        enabled = true,
                        listeningPort = 47833,
                        lanBeaconActive = true,
                    )
                }
        } else {
            // 引擎暂无 stopHost；关闭仅更新界面状态，进程重启后释放监听。
            _host.value = _host.value.copy(enabled = false, listeningPort = null, lanBeaconActive = false)
        }
    }

    override suspend fun addSelfHostedServer(
        label: String,
        url: String,
        username: String,
        password: String,
    ): String = "self-$url"

    override suspend fun confirmFingerprint(serverId: String, accepted: Boolean) = Unit

    override suspend fun importIdentity(json: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("引擎暂未提供导入接口"))

    override suspend fun setDeviceName(name: String) = withContext(Dispatchers.IO) {
        runCatching { engine?.setDeviceName(name) }
        Unit
    }

    override suspend fun availableRoutes(deviceFingerprint: String): List<RouteOption> = emptyList()

    override suspend fun discoveredDevices(): List<PairedDevice> = withContext(Dispatchers.IO) {
        val target = engine ?: return@withContext emptyList()
        startDiscoveryIfNeeded(target)
        runCatching {
            target.getDevices().map { it.toPairedDevice() }
        }.getOrDefault(emptyList())
    }

    override suspend fun loginAccount(
        backendUrl: String,
        username: String,
        password: String,
        kind: LoginKind,
        register: Boolean,
    ): Result<AccountSessionInfo> = withContext(Dispatchers.IO) {
        val target = engine ?: return@withContext Result.failure(
            IllegalStateException("引擎未加载"),
        )
        runCatching {
            val kindName = if (kind == LoginKind.OFFICIAL) "official" else "self"
            val session = if (register) {
                target.registerAccount(backendUrl, username, password, kindName)
            } else {
                target.loginAccount(backendUrl, username, password, kindName)
            }
            AccountSessionInfo(
                id = session.account.id,
                name = session.account.name,
                kind = if (session.account.kind == "official") LoginKind.OFFICIAL else LoginKind.SELF_HOSTED,
                backendUrl = session.backendUrl,
            )
        }
    }

    override fun logoutAccount(): Boolean =
        runCatching { engine?.logoutAccount() == true }.getOrDefault(false)

    override fun currentAccount(): AccountSessionInfo? {
        val session = runCatching { engine?.currentAccount() }.getOrNull() ?: return null
        return AccountSessionInfo(
            id = session.account.id,
            name = session.account.name,
            kind = if (session.account.kind == "official") LoginKind.OFFICIAL else LoginKind.SELF_HOSTED,
            backendUrl = session.backendUrl,
        )
    }

    override suspend fun measureLatency(url: String): Long? = withContext(Dispatchers.IO) {
        runCatching { engine?.measureLatency(url)?.toLong()?.takeIf { it > 0L } }.getOrNull()
    }

    override fun tailscaleStatus(): TailscaleStatusInfo {
        val status = runCatching { engine?.tailscaleStatus() }.getOrNull()
            ?: return TailscaleStatusInfo(false, false, null)
        return TailscaleStatusInfo(
            configured = status.configured,
            running = status.running,
            tailnetIp = status.tailnetIp,
        )
    }

    override fun deviceName(): String =
        runCatching { engine?.deviceName() }.getOrNull().orEmpty().ifBlank { "此设备" }

    override suspend fun configureBackend(
        backendUrl: String?,
        certFingerprint: String?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val target = engine ?: return@withContext Result.failure(
            IllegalStateException("引擎未加载"),
        )
        runCatching { target.configureBackend(backendUrl, certFingerprint) }
    }

    override suspend fun loginTailscale(authKey: String): Result<String> =
        withContext(Dispatchers.IO) {
            val target = engine ?: return@withContext Result.failure(
                IllegalStateException("引擎未加载"),
            )
            runCatching {
                target.configureTailscale(authKey)
                target.startTailscale()
            }
        }

    private fun startDiscoveryIfNeeded(target: MofoEngine) {
        if (discoveryStarted) return
        runCatching { target.startDiscovery() }
        discoveryStarted = true
    }

    private fun deviceNameOf(fingerprint: String): String? =
        runCatching {
            engine?.getDevices()?.firstOrNull { it.fingerprint == fingerprint }?.name
        }.getOrNull()

    private fun DeviceInfo.toPairedDevice(): PairedDevice = PairedDevice(
        id = fingerprint,
        name = name.ifBlank { fingerprint.take(8) },
        fingerprint = fingerprint,
        lastSeenEpochMs = null,
        viaTailnet = source == "tailnet",
        lastServerId = null,
        online = true,
        os = DeviceOs.WINDOWS,
    )

    private fun fail(message: String): SessionState =
        SessionState.Failed(FailureReason.UNKNOWN, message)
}
