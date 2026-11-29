// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.model

/** 登录类型：官方公益账号 / 自建 TUI / Tailscale。 */
enum class LoginKind { NONE, OFFICIAL, SELF_HOSTED, TAILSCALE }

/**
 * 一条登录信息。
 *
 * 自建服务器展示 TUI 的名称与账号，密码只保留掩码；Tailscale 展示节点名。
 */
data class LoginAccount(
    val kind: LoginKind,
    val displayName: String,
    val serverName: String? = null,
    val maskedPassword: String? = null,
    val loggedIn: Boolean = false,
)

/**
 * 账号状态。默认显示优先级：官方 > 自建 TUI > Tailscale；
 * preferredKind 由用户在「我的」里手动指定，覆盖默认顺序。
 */
data class AccountState(
    val accounts: List<LoginAccount> = demoAccounts(),
    val preferredKind: LoginKind? = null,
) {
    fun primaryAccount(): LoginAccount? {
        val loggedIn = accounts.filter { it.loggedIn && it.kind != LoginKind.NONE }
        if (loggedIn.isEmpty()) return null
        preferredKind?.let { preferred ->
            loggedIn.firstOrNull { it.kind == preferred }?.let { return it }
        }
        return loggedIn.minByOrNull { priority(it.kind) }
    }

    fun accountOf(kind: LoginKind): LoginAccount? = accounts.firstOrNull { it.kind == kind }

    private fun priority(kind: LoginKind): Int = when (kind) {
        LoginKind.OFFICIAL -> 0
        LoginKind.SELF_HOSTED -> 1
        LoginKind.TAILSCALE -> 2
        LoginKind.NONE -> 3
    }
}

/** 登录状态文案。 */
fun LoginKind.label(): String = when (this) {
    LoginKind.OFFICIAL -> "官方账号"
    LoginKind.SELF_HOSTED -> "自建服务器"
    LoginKind.TAILSCALE -> "Tailscale"
    LoginKind.NONE -> "未登录"
}

/** 演示账号：三种登录都覆盖，默认官方在线。 */
fun demoAccounts(): List<LoginAccount> = listOf(
    LoginAccount(
        kind = LoginKind.OFFICIAL,
        displayName = "辰林 · MoFo",
        serverName = "MoFo 公益服务器",
        loggedIn = true,
    ),
    LoginAccount(
        kind = LoginKind.SELF_HOSTED,
        displayName = "chenlin",
        serverName = "老辰的家",
        maskedPassword = "••••••",
        loggedIn = true,
    ),
    LoginAccount(
        kind = LoginKind.TAILSCALE,
        displayName = "chenlin-laptop",
        serverName = "tailnet",
        loggedIn = true,
    ),
)
