// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.flow.StateFlow

enum class SessionPurpose(val wire: String) { Diagnostic("diagnostic_echo"), RemoteControl("media_session") }
enum class MediaRole { Client, Host }

enum class MediaAuthorizationSource { ControlPlane, Tailscale }

/** 来自79的真实节点与登录代次；平台仍须向同Engine领取并校验Rust owner。 */
data class TailnetMediaIdentity(
    val currentNode: String, val localGeneration: ULong, val localIp: String, val peerIp: String,
    val peerName: String,
)

/** 已核对的批准描述；不能自行创建原生授权。TS的旧profileId/publicKey字段为空。 */
data class MediaAuthorization(
    val routeId: String, val profileId: String, val sessionId: String, val peerDeviceId: String,
    val peerPublicKey: String, val role: MediaRole, val generation: ULong, val expiresAt: Long,
    val source: MediaAuthorizationSource = MediaAuthorizationSource.ControlPlane,
    val tailnet: TailnetMediaIdentity? = null,
)

data class MediaTarget(val mediaId: ULong, val generation: ULong)

/** available表示已安装真实角色流程且能发起所需系统授权；不表示授权或媒体成功。 */
data class MediaPlatformState(
    val clientAvailable: Boolean = false, val hostAvailable: Boolean = false,
    val clientReason: String = "当前平台尚未接入远程画面", val hostReason: String = "当前平台尚未接入屏幕共享",
    val permissionHint: String? = null, val pairingPin: String? = null,
    val pairingSessionId: String? = null, val pairingAttemptId: String? = null,
    val volumeAvailable: Boolean = false, val inputAvailable: Boolean = false, val fullscreenAvailable: Boolean = false,
    val volume: Int = 100, val inputEnabled: Boolean = false, val fullscreen: Boolean = false,
) {
    fun available(role: MediaRole) = if (role == MediaRole.Client) clientAvailable else hostAvailable
}

/**
 * 平台所有者负责真实权限、窗口、可信transport和适配器生命周期；所有阻塞工作放在后台。
 * start按source校验同Engine的认证引用或Tailnet owner、一次领取真实route，返回58的OperationAccepted原始JSON。
 * host调用media.host.prepare；client读取可信offer并挂载Surface后调用media.client.start。
 * interrupt须与start并发，立即取消权限/offer/启动等待，不能等待start使用的锁。
 * release须等待原生join及登记注销成功；busy抛异常并保留所有者和资源，以便再次调用。
 */
interface MediaPlatformPort {
    val streamConfigurationPort: StreamConfigurationPort? get() = null
    val state: StateFlow<MediaPlatformState>
    suspend fun start(authorization: MediaAuthorization): String
    suspend fun interrupt(authorization: MediaAuthorization)
    suspend fun release(authorization: MediaAuthorization)
    /** UI销毁时由Application级所有者启动同样的interrupt/撤销/stop/join/注销流程，失败保留可重试资源。 */
    fun onUiDetached(authorization: MediaAuthorization?)
    suspend fun setVolume(target: MediaTarget, percent: Int)
    /** 关闭输入须发送ReleaseAll；平台失焦和停止也必须释放所有按下状态。 */
    suspend fun setInputEnabled(target: MediaTarget, enabled: Boolean)
    suspend fun setFullscreen(target: MediaTarget, enabled: Boolean)
}
