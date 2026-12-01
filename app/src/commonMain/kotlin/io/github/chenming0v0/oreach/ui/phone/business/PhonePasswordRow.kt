// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*

/** 页面独占密码值；导航、身份动作和页面卸载使旧读取立即失效。 */
@Composable
internal fun PhonePasswordRow(state: PhoneUiState) {
    val identity = state.snapshot.account.displayIdentity ?: return
    if (identity.source == IdentitySource.Tailscale) return
    val runtime = state.actions as? UiRuntime
    if (runtime == null) { DialogRow("账号密码", "当前预览不可读取"); return }
    val password = rememberUiPasswordState(runtime)
    DisposableEffect(state, password) {
        val hide: () -> Unit = password::hide
        state.registerPasswordHider(hide)
        onDispose { password.hide(); state.unregisterPasswordHider(hide) }
    }
    DisposableEffect(password, state.passwordEpoch) {
        password.hide()
        onDispose { password.hide() }
    }
    val text = if (!password.revealed) "••••••••" else when (val result = password.result) {
        is PasswordDisplayResult.Saved -> result.value
        PasswordDisplayResult.NotSaved -> "未保存，请重新登录"
        PasswordDisplayResult.NoPassword -> "此身份没有账号密码"
        PasswordDisplayResult.Unavailable -> "暂时无法读取密码"
        null -> "正在读取…"
    }
    DialogRow("账号密码", text, end = {
        PhoneIconButton(if (password.revealed) "eye-off" else "eye") {
            if (password.revealed) password.hide() else password.reveal()
        }
    })
}
