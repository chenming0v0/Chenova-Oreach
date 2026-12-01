// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** 只用真实HTTPS登录响应填入共享账号存储；不会预置批准或媒体授权。 */
internal fun CloudMediaUi.prepareProfile() = runBlocking {
    val url = args.getString("controlUrl") ?: error("缺少云端HTTPS controlUrl")
    val pin = args.getString("controlPin") ?: error("缺少云端HTTPS证书pin")
    val user = args.getString("controlUser") ?: error("缺少云端账号")
    val password = args.getString("controlPassword") ?: error("缺少云端临时账号密码")
    val request = JSONObject().put("url", url).put("fingerprint", pin).put("method", "POST").put("path", "/v0/auth/login")
        .put("body", JSONObject().put("username", user).put("password", password))
    registration.stage(CloudRegistrationDiagnostics.Stage.login_requested)
    val login = JSONObject(app.native.request("backend", request.toString()))
    check(login.getString("token_type") == "Bearer")
    val token = login.getString("access_token")
    val expiry = login.getLong("expires_at").toString()
    registration.stage(CloudRegistrationDiagnostics.Stage.login_validated)
    val profiles = JSONObject().put("profiles", JSONArray().put(JSONObject()
        .put("id", "media75").put("name", "Media75 cloud").put("url", url).put("fingerprint", pin).put("certificate_pem", ""))).toString()
    app.secrets.write("server-profiles", profiles)
    app.secrets.write("selected-profile", "media75")
    app.secrets.write("profile-media75", token)
    app.secrets.write("expiry-media75", expiry)
    app.secrets.write("login-time-media75", System.currentTimeMillis().toString())
    app.secrets.delete("registration-paused-media75")
    registration.stage(CloudRegistrationDiagnostics.Stage.store_written)
    // 仅记录读回是否匹配；诊断读取失败不改变初始化结果。
    runCatching {
        registration.storage(
            profileMatches = app.secrets.read("server-profiles") == profiles,
            selectedMatches = app.secrets.read("selected-profile") == "media75",
            tokenMatches = app.secrets.read("profile-media75") == token,
            expiryMatches = app.secrets.read("expiry-media75") == expiry,
            loginTimePresent = app.secrets.read("login-time-media75")?.toLongOrNull() != null,
            registrationPaused = app.secrets.read("registration-paused-media75") == "true",
        )
    }.onFailure { registration.storageError(it) }
}
