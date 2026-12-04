// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import io.github.chenming0v0.oreach.domain.PasswordDisplayResult

/** “我的”页面临时持有的显隐状态；隐藏或身份变化会丢弃读取结果。 */
internal data class PasswordVisibilityState(
    val identityId: String? = null,
    val isRevealed: Boolean = false,
    val result: PasswordDisplayResult? = null,
) {
    fun beginReveal() = copy(isRevealed = true, result = null)
    fun finishReveal(forIdentity: String, value: PasswordDisplayResult) =
        if (isRevealed && identityId == forIdentity) copy(result = value) else this
    fun hide() = copy(isRevealed = false, result = null)
    fun forIdentity(value: String?) = if (identityId == value) this else PasswordVisibilityState(value)
}
