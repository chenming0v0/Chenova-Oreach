// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 页面短暂持有注册凭据；生成动作后立即清除密码和邀请码。 */
class RegistrationDraft {
    var username by mutableStateOf("")
    var password by mutableStateOf("")
    var inviteCode by mutableStateOf("")

    fun takeAction(profileId: String): UiAction.RegisterAccount {
        val normalizedUsername = username.trim()
        username = normalizedUsername
        return UiAction.RegisterAccount(
            profileId, normalizedUsername, password, inviteCode,
        ).also { clearSecrets() }
    }

    fun clearSecrets() {
        password = ""
        inviteCode = ""
    }
}
