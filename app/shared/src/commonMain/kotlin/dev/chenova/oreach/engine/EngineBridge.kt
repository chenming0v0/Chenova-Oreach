// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.engine

import dev.chenova.oreach.ui.model.HostState
import dev.chenova.oreach.ui.model.PairedDevice
import dev.chenova.oreach.ui.model.RouteOption
import dev.chenova.oreach.ui.model.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Rust 引擎（UniFFI 绑定）的 Kotlin 侧接口。
 *
 * M1 引擎尚未接入，使用 [NoopEngineBridge] 撑起 UI；M2 由 ffi 生成的绑定提供真实实现。
 */
interface EngineBridge {
    /** 引擎原生库是否成功加载。 */
    val isAvailable: Boolean

    val session: StateFlow<SessionState>
    val host: StateFlow<HostState>

    /** 发起连接，对端以身份指纹标识。 */
    suspend fun connect(deviceFingerprint: String, serverId: String): SessionState

    fun disconnect()

    /** 被控端开关。 */
    suspend fun setHostEnabled(enabled: Boolean)

    /** 添加自建服务器配置档，返回生成的配置档 id。 */
    suspend fun addSelfHostedServer(label: String, url: String, username: String, password: String): String

    /** TOFU 指纹确认：首次信任或指纹变更时调用。 */
    suspend fun confirmFingerprint(serverId: String, accepted: Boolean)

    /** 导入 `.ornkey` 身份密钥（JSON 格式见协议 spec）。 */
    suspend fun importIdentity(json: String): Result<Unit>

    suspend fun setDeviceName(name: String)

    /**
     * 查询该设备可用的连接线路（公益 / 自建 / Tailscale / 局域网）。
     *
     * v0 返回演示线路；M2 由引擎做真实探测与排序。
     */
    suspend fun availableRoutes(deviceFingerprint: String): List<RouteOption>

    /** 当前局域网发现的设备（真实 beacon 结果，空表示没发现）。 */
    suspend fun discoveredDevices(): List<PairedDevice>
}

/** M1 空实现：状态恒为断开，操作静默失败，供 UI 骨架跑通。 */
class NoopEngineBridge : EngineBridge {
    override val isAvailable: Boolean = false
    override val session = MutableStateFlow<SessionState>(SessionState.Disconnected)
    override val host = MutableStateFlow(HostState(enabled = false, deviceName = "此设备", listeningPort = null, lanBeaconActive = false))

    override suspend fun connect(deviceFingerprint: String, serverId: String): SessionState =
        SessionState.Failed(dev.chenova.oreach.ui.model.FailureReason.UNKNOWN, "引擎未接入（M1 骨架）")

    override fun disconnect() = Unit

    override suspend fun setHostEnabled(enabled: Boolean) = Unit

    override suspend fun addSelfHostedServer(label: String, url: String, username: String, password: String): String =
        "self-$url"

    override suspend fun confirmFingerprint(serverId: String, accepted: Boolean) = Unit

    override suspend fun importIdentity(json: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("引擎未接入（M1 骨架）"))

    override suspend fun setDeviceName(name: String) = Unit

    override suspend fun availableRoutes(deviceFingerprint: String): List<RouteOption> = emptyList()

    override suspend fun discoveredDevices(): List<PairedDevice> = emptyList()
}
