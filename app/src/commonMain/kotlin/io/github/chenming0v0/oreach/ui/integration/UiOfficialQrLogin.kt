// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.chenming0v0.oreach.domain.InputFailure
import io.github.chenming0v0.oreach.domain.OfficialQrChallenge
import io.github.chenming0v0.oreach.domain.OfficialQrPreview
import io.github.chenming0v0.oreach.domain.noticeFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

internal val LocalOfficialQrLogin = staticCompositionLocalOf<UiOfficialQrLogin?> { null }

internal class UiOfficialQrLogin(private val runtime: UiRuntime) {
    suspend fun begin(): OfficialQrChallenge = runtime.accounts.beginOfficialQrLogin()

    suspend fun preview(requestId: String): OfficialQrPreview = withAccount {
        runtime.accounts.previewOfficialQrLogin(requestId)
    }

    suspend fun approve(preview: OfficialQrPreview) = withAccount {
        runtime.accounts.approveOfficialQrLogin(preview)
    }

    suspend fun poll(challenge: OfficialQrChallenge): Boolean = withAccount {
        runtime.accounts.pollOfficialQrLogin(challenge).also { complete -> if (complete) runtime.publish() }
    }

    fun discard(challenge: OfficialQrChallenge) {
        runtime.scope.launch {
            try { runtime.accounts.cancelOfficialQrLogin(challenge) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* 未送达的取消在短时请求过期时由服务器回收。 */ }
        }
    }

    fun remaining(expiresAt: Long): Long = (expiresAt - runtime.clock() / 1000).coerceAtLeast(0)

    private suspend fun <T> withAccount(action: suspend () -> T): T = runtime.accountGate.withLock {
        runtime.accounts.state.first { it.loaded && !it.busy }
        action()
    }
}

internal fun officialQrError(error: Throwable): String {
    val notice = noticeFor(error)
    return when ((error as? InputFailure)?.code ?: notice.code) {
        "qr_unavailable", "not_found" -> "官方服务器暂未提供此扫码请求，请重新生成二维码或使用密码登录。"
        "challenge_expired" -> "扫码请求已过期或已使用，请在电脑上重新生成。"
        "state_conflict" -> "扫码请求已变更，请在电脑上重新生成。"
        "unauthorized", "unauthenticated", "forbidden" -> "请先登录有效的官方账号，再扫描电脑登录码。"
        else -> notice.message
    }
}
