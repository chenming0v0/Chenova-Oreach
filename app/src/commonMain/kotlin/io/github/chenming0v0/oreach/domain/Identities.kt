// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

enum class IdentitySource(val label: String) { Official("官方"), SelfHosted("自建"), Tailscale("Tailscale") }
enum class IdentityStatus(val label: String) { Valid("已登录"), Unverified("待验证"), Offline("暂时离线"), Expired("会话已失效"), SignedOut("未登录") }

/** 只含展示信息；令牌始终通过 ProfileRepository 单独读取。 */
data class LoginIdentity(
    val id: String,
    val source: IdentitySource,
    val sourceName: String,
    val username: String,
    val accountId: String,
    val lastLoginAt: Long,
    val expiresAt: Long? = null,
    val status: IdentityStatus = IdentityStatus.Valid,
    val renewable: Boolean = false,
) {
    fun rememberedAt(now: Long): Boolean {
        if (validAt(now)) return true
        if (source != IdentitySource.Official || status == IdentityStatus.Expired || status == IdentityStatus.SignedOut) return false
        // 官方账号可在等待续期时保留。旧登录只能在原访问令牌有效期内保留离线身份。
        return renewable || (status == IdentityStatus.Offline && expiresAt != null && expiresAt > now)
    }
    fun validAt(now: Long): Boolean = status == IdentityStatus.Valid && (expiresAt == null || expiresAt > now)
}

data class IdentitySelection(val identities: List<LoginIdentity> = emptyList(), val pinnedId: String? = null) {
    fun displayed(now: Long): LoginIdentity? {
        val valid = identities.filter { it.rememberedAt(now) }
        return valid.firstOrNull { it.id == pinnedId }
            ?: valid.sortedWith(compareBy<LoginIdentity> { it.source.ordinal }.thenByDescending { it.lastLoginAt }).firstOrNull()
    }

    fun reconciled(now: Long): IdentitySelection = copy(
        identities = identities.map { if (it.status == IdentityStatus.Valid && !it.rememberedAt(now)) it.copy(status = IdentityStatus.Expired) else it },
        pinnedId = pinnedId?.takeIf { id -> identities.any { it.id == id && it.rememberedAt(now) } },
    )
}
