// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.state

import dev.chenova.oreach.storage.PlatformStorage
import dev.chenova.oreach.ui.model.DeviceOs
import dev.chenova.oreach.ui.model.LoginKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 自建服务器配置（密码不落盘，连接时再输入）。 */
@Serializable
data class StoredServer(
    val id: String,
    val label: String,
    val url: String,
    val username: String,
    val fingerprint: String? = null,
)

/** 最近连接过的设备。 */
@Serializable
data class StoredRecentDevice(
    val host: String,
    val name: String,
    val fingerprint: String,
    val lastConnectedAt: Long,
    val os: String = DeviceOs.WINDOWS.name,
)

/** 全量本地状态。 */
@Serializable
data class PersistedUiState(
    val deviceName: String = "此设备",
    val preferredLogin: LoginKind? = null,
    val selectedRouteId: String? = null,
    val defaultServerId: String = "community",
    val servers: List<StoredServer> = emptyList(),
    val recentDevices: List<StoredRecentDevice> = emptyList(),
    /** M2 简化：Tailscale auth key 明文保存在本机用户目录。 */
    val tailscaleAuthKey: String? = null,
)

/** JSON 编解码；文件损坏时回退默认值。 */
object UiStateCodec {
    private const val FILE_NAME = "ui-state.json"

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun load(): PersistedUiState {
        val text = PlatformStorage.read(FILE_NAME) ?: return PersistedUiState()
        return runCatching { json.decodeFromString<PersistedUiState>(text) }
            .getOrElse { PersistedUiState() }
    }

    fun save(state: PersistedUiState) {
        PlatformStorage.write(FILE_NAME, json.encodeToString(PersistedUiState.serializer(), state))
    }

    internal fun encode(state: PersistedUiState): String =
        json.encodeToString(PersistedUiState.serializer(), state)

    internal fun decode(text: String): PersistedUiState =
        json.decodeFromString<PersistedUiState>(text)
}
