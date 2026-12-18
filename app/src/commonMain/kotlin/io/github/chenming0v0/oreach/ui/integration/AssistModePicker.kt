// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.AssistCode
import io.github.chenming0v0.oreach.domain.validCustomCode
import io.github.chenming0v0.oreach.ui.desktop.DSmallButton
import io.github.chenming0v0.oreach.ui.desktop.DTextField

@Composable
internal fun AssistModePicker(invite: AssistCode?, busy: Boolean, policy: AssistRefreshPolicy, save: (String?, Boolean) -> Unit) {
    var expanded by remember(invite) { mutableStateOf(false) }
    var draft by remember(invite) { mutableStateOf("") }
    val mode = when {
        invite?.customOnly == true -> "仅使用自定义验证码"
        invite?.custom != null -> "同时使用两种验证码"
        else -> "仅使用临时验证码"
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DSmallButton("验证方式：$mode", enabled = !busy, leadingIcon = "chev-d") {
            expanded = !expanded
            draft = if (expanded) invite?.custom.orEmpty() else ""
        }
        if (expanded) {
            DSmallButton(if (policy.automatic) "每次远控结束刷新" else "手动刷新", enabled = !busy) {
                policy.automatic = !policy.automatic
            }
            DSmallButton("仅使用临时验证码", enabled = !busy) { save(null, false) }
            DTextField(draft, { if (!busy) draft = it.take(16) }, Modifier.fillMaxWidth(),
                placeholder = "8–16 位英文字母和数字", password = true)
            DSmallButton("仅使用自定义验证码", enabled = !busy && validCustomCode(draft)) { save(draft, true) }
            DSmallButton("同时使用两种验证码", enabled = !busy && validCustomCode(draft)) { save(draft, false) }
        }
    }
}

/** 只跟踪本机实际接收的协助会话，普通同账号连接不触发换码。 */
internal class AssistRefreshPolicy {
    var automatic by mutableStateOf(true)
    private var session: String? = null

    fun ended(value: UiSnapshot): Boolean {
        val profile = value.hostProfile()
        val current = value.media.authorization
        if (profile == null) {
            session = null
            return false
        }
        if (current?.role == io.github.chenming0v0.oreach.domain.MediaRole.Host &&
            current.profileId == profile.profileId && value.media.retainsResources && profile.sessions.any {
                it.id == current.sessionId && it.assisted && it.target.deviceId == profile.deviceId
            }) {
            session = current.sessionId
        }
        if (session == null || value.media.retainsResources || value.hostProtected) return false
        session = null
        return true
    }
}
