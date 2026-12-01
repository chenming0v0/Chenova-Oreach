// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.Job

/** 每个账号页面独占；页面卸载、身份或密码版本变化立即丢弃值及迟到读取。 */
class UiPasswordState(private val accounts: AccountStore) {
    var result by mutableStateOf<PasswordDisplayResult?>(null)
        private set
    var revealed by mutableStateOf(false)
        private set
    private var read: Job? = null
    private var ticket = 0
    fun hide() { ticket++; read?.cancel(); read = null; revealed = false; result = null }
    fun reveal() {
        hide()
        val identity = accounts.state.value.displayIdentity ?: return
        val revision = accounts.state.value.passwordDisplayRevision
        val request = ticket
        revealed = true
        read = accounts.loadDisplayedPassword(identity.id, revision) { value ->
            if (request == ticket && revealed) result = value
        }
    }
}

@Composable
fun rememberUiPasswordState(runtime: UiRuntime): UiPasswordState {
    val account by runtime.accounts.state.collectAsState()
    val state = remember(runtime) { UiPasswordState(runtime.accounts) }
    DisposableEffect(state, account.displayIdentity?.id, account.passwordDisplayRevision, account.displayIdentity?.status) {
        state.hide()
        onDispose { state.hide() }
    }
    return state
}
