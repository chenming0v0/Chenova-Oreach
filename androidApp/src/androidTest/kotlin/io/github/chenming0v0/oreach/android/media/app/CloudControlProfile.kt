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
    val login = JSONObject(app.native.request("backend", request.toString()))
    check(login.getString("token_type") == "Bearer")
    app.secrets.write("server-profiles", JSONObject().put("profiles", JSONArray().put(JSONObject()
        .put("id", "media75").put("name", "Media75 cloud").put("url", url).put("fingerprint", pin).put("certificate_pem", ""))).toString())
    app.secrets.write("selected-profile", "media75")
    app.secrets.write("profile-media75", login.getString("access_token"))
    app.secrets.write("expiry-media75", login.getLong("expires_at").toString())
    app.secrets.write("login-time-media75", System.currentTimeMillis().toString())
    app.secrets.delete("registration-paused-media75")
}
