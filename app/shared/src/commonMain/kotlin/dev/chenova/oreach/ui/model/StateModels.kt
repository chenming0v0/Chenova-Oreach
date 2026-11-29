// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.model

/** 会话状态机：断开 -> 发现/打洞 -> 握手 -> 会话中，失败/超时回断开并带原因。 */
sealed interface SessionState {
    data object Disconnected : SessionState

    /** 信令注册/寻址中。 */
    data class Discovering(val serverLabel: String) : SessionState

    data class HolePunching(val candidatesTried: Int, val candidatesTotal: Int) : SessionState

    data class Handshaking(val step: HandshakeStep) : SessionState

    data class Connected(
        val peerName: String,
        val peerFingerprint: String,
        val latencyMs: Int,
        val sinceEpochMs: Long,
    ) : SessionState

    data class Failed(val reason: FailureReason, val detail: String? = null) : SessionState
}

enum class HandshakeStep { HELLO, HELLO_ACK, KX, KX_CONFIRM }

enum class FailureReason {
    TIMEOUT,
    VERSION_MISMATCH,
    FINGERPRINT_MISMATCH,
    NAT_BLOCKED,
    AUTH_REJECTED,
    CANCELLED,
    UNKNOWN,
}

/** 已配对设备（M1 为内存态，持久化在 M2 接入）。 */
data class PairedDevice(
    val id: String,
    val name: String,
    val fingerprint: String,
    val lastSeenEpochMs: Long?,
    val viaTailnet: Boolean,
    val lastServerId: String?,
    val online: Boolean = false,
    val os: DeviceOs = DeviceOs.WINDOWS,
)

/** 设备系统类型（列表卡片图标用）。 */
enum class DeviceOs { WINDOWS, ANDROID }

/** 被控端开关状态。 */
data class HostState(
    val enabled: Boolean,
    val deviceName: String,
    val listeningPort: Int?,
    val lanBeaconActive: Boolean,
)

/** 服务器配置档：公益服务器固定第一个，自建可多个。 */
sealed interface ServerProfile {
    val id: String

    data class Community(override val id: String = "community") : ServerProfile

    data class SelfHosted(
        override val id: String,
        val label: String,
        val url: String,
        val username: String,
        val fingerprint: String?,
        val fingerprintPending: Boolean,
    ) : ServerProfile
}

/** 服务器证书指纹确认弹窗状态。 */
data class TofuChallenge(
    val serverId: String,
    val url: String,
    val fingerprint: String,
    val isFirstTrust: Boolean,
)

/** 设置页的本机身份信息。 */
data class IdentityInfo(
    val deviceName: String,
    val fingerprint: String,
    val hasSeedKey: Boolean,
)
