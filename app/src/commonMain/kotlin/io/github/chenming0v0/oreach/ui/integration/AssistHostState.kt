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
    private val send: (UiAction.IssueAssistCode, (UiResult) -> Unit) -> Unit,
) {
    var publicId by mutableStateOf<String?>(null)
        private set
    var mode by mutableStateOf(AssistMode.Temporary)
        private set
    var automatic by mutableStateOf(true)
    var busy by mutableStateOf(false)
        private set
    var invitation by mutableStateOf<AssistCode?>(null)
        private set
    private var session: String? = null
    private var retired = false

    fun retire() {
        retired = true
        invitation = null
        publicId = null
    }

    fun request(disable: Boolean, custom: String? = null, customOnly: Boolean = false) {
        if (retired || busy) return
        busy = true
        if (disable) invitation = null
        send(UiAction.IssueAssistCode(owner.profile, disable, custom, customOnly, owner)) { result ->
            busy = false
            if (!retired && !disable && result is UiResult.Completed) {
                val issued = result.assistCode ?: return@send
                publicId = issued.assistId
                mode = when {
                    issued.customOnly -> AssistMode.Custom
                    issued.custom != null -> AssistMode.Both
                    else -> AssistMode.Temporary
                }
                invitation = issued
            }
        }
    }

    fun update(snapshot: UiSnapshot, profile: ControlProfile) {
        if (publicId == null) publicId = snapshot.account.servers[owner.profile]?.devices
            ?.firstOrNull { it.id == owner.device }?.assistId
        val current = snapshot.media.authorization
        if (current?.role == MediaRole.Host && current.profileId == owner.profile && profile.sessions.any {
                it.id == current.sessionId && it.assisted && it.target.deviceId == owner.device
            }) session = current.sessionId
        val previous = invitation ?: return
        if (session != null && !snapshot.media.retainsResources && !snapshot.hostProtected) {
            session = null
            invitation = null
            if (automatic) request(false, previous.custom, previous.customOnly)
        } else if (session == null && previous.expiresAt <= snapshot.nowMillis / 1000) invitation = null
    }
}

internal fun AssistHostState?.reconcileHost(snapshot: UiSnapshot,
    send: (UiAction.IssueAssistCode, (UiResult) -> Unit) -> Unit): AssistHostState? {
    val profile = snapshot.hostProfile()
    val next = profile?.assistOwner()
    if (this?.owner != next) this?.retire()
    if (profile == null || next == null) return null
    val state = this?.takeIf { it.owner == next } ?: AssistHostState(next, send)
    state.update(snapshot, profile)
    return state
}
