// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

internal const val REGISTRATION_PASSWORD_HINT = "须含大写字母、小写字母和英文符号（如 .、!），不强制数字。"

/** 与服务端注册契约一致；登录不追溯校验新密码强度。 */
internal fun registrationInputError(username: String, password: String): String? = when {
    !Regex("[a-z0-9_]{3,32}").matches(username.trim()) -> "registration_username"
    password.count { it !in '\uDC00'..'\uDFFF' } !in 10..128 -> "registration_password_length"
    password.none { it in 'A'..'Z' } -> "registration_password_uppercase"
    password.none { it in 'a'..'z' } -> "registration_password_lowercase"
    password.none { it in '!'..'/' || it in ':'..'@' || it in '['..'`' || it in '{'..'~' } -> "registration_password_symbol"
    else -> null
}
