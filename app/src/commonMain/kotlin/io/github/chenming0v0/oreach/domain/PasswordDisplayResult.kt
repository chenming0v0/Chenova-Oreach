// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

/** 由用户主动查看后返回的短时凭据结果，不写入 AccountState 或其它持久数据。 */
sealed class PasswordDisplayResult {
    data class Saved(val value: String) : PasswordDisplayResult() {
        override fun toString(): String = "Saved([redacted])"
    }
    object NotSaved : PasswordDisplayResult()
    object NoPassword : PasswordDisplayResult()
    object Unavailable : PasswordDisplayResult()
}
