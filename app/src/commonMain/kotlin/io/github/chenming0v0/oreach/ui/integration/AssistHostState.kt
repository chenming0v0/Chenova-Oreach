// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*

internal enum class AssistMode(val label: String) {
    Temporary("仅使用临时验证码"), Custom("仅使用自定义验证码"), Both("同时使用两种验证码")
}

data class AssistOwner(val profile: String, val account: String, val device: String, val instance: String)

internal fun ControlProfile.assistOwner() = AssistOwner(profileId, accountId, deviceId, instanceId)

/** 邀请与展示编号分开管理。切换身份时丢弃整个状态，包括尚未返回的请求。 */
internal class AssistHostState(
    val owner: AssistOwner,
    val registrationExpiresAt: Long? = null,
    private val send: (UiAction.IssueAssistCode, (UiResult) -> Unit) -> Unit,
) {
    var publicId by mutableStateOf<String?>(null)
        private set
    var mode by mutableStateOf(AssistMode.Temporary)
        private set
    var automatic by mutableStateOf(true)
    var checked by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var invitation by mutableStateOf<AssistCode?>(null)
        private set
    private var session: String? = null
    private var retired = false
    private var nowSeconds = 0L

    fun retire() {
        retired = true
        checked = false
        busy = false
        error = null
        invitation = null
        publicId = null
    }

    fun request(disable: Boolean, custom: String? = null, customOnly: Boolean = false) {
        if (retired || busy || (!disable && checked && invitation == null)) return
        val wasChecked = checked
        busy = true
        checked = !disable
        error = null
        // 关闭会先撤销本机邀请，换码也可能已在服务器生效。失败时只回滚开关，不恢复旧码。
        invitation = null
        session = null
        send(UiAction.IssueAssistCode(owner.profile, disable, custom, customOnly, owner, registrationExpiresAt)) { result ->
            if (retired) return@send
            busy = false
            if (disable && result is UiResult.Completed) return@send
            val issued = (result as? UiResult.Completed)?.assistCode
            if (disable || issued?.assistId == null || issued.expiresAt <= nowSeconds) {
                checked = wasChecked
                val reason = (result as? UiResult.Unavailable)?.reason ?: "未收到有效的协助凭证。"
                error = when {
                    disable -> "关闭未确认，请重试关闭。$reason"
                    wasChecked -> "换码未确认，请先关闭协助。$reason"
                    else -> reason
                }
                return@send
            }
            publicId = issued.assistId
            mode = when {
                issued.customOnly -> AssistMode.Custom
                issued.custom != null -> AssistMode.Both
                else -> AssistMode.Temporary
            }
            invitation = issued
        }
    }

    fun update(snapshot: UiSnapshot, profile: ControlProfile) {
        if (retired) return
        nowSeconds = snapshot.nowMillis / 1000
        if (publicId == null) publicId = snapshot.account.servers[owner.profile]?.devices
            ?.firstOrNull { it.profileId == owner.profile && it.id == owner.device }?.assistId
        val previous = invitation ?: return
        val current = snapshot.media.authorization
        if (current?.role == MediaRole.Host && current.profileId == owner.profile && profile.sessions.any {
                it.id == current.sessionId && it.assisted && it.target.deviceId == owner.device
            }) session = current.sessionId
        if (session != null && !snapshot.media.retainsResources && !snapshot.hostProtected) {
            session = null
            invitation = null
            checked = false
            if (automatic) request(false, previous.custom, previous.customOnly)
        } else if (session == null && previous.expiresAt <= nowSeconds) {
            invitation = null
            checked = false
        }
    }
}

internal fun AssistHostState?.reconcileHost(snapshot: UiSnapshot,
    send: (UiAction.IssueAssistCode, (UiResult) -> Unit) -> Unit): AssistHostState? {
    val profile = snapshot.hostProfile()
    val next = profile?.assistOwner()
    // 设备凭据有效期在登记时固定，续租只变更 leaseExpiresAt。重新登记会丢弃引擎中的旧邀请。
    val retained = this?.takeIf { it.owner == next && it.registrationExpiresAt == profile?.expiresAt }
    if (retained == null) this?.retire()
    if (profile == null || next == null) return null
    val state = retained ?: AssistHostState(next, profile.expiresAt, send)
    state.update(snapshot, profile)
    return state
}
