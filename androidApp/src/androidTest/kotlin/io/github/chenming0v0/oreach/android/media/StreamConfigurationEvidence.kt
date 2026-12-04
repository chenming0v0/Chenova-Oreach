// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.domain.StreamPreference
import org.json.JSONObject
import java.io.File

/** 绑定本轮真实源码、APK和批准；不从请求值构造编码器观察。 */
internal object StreamConfigurationEvidence {
    fun binding(): JSONObject = JSONObject().apply {
        val args = InstrumentationRegistry.getArguments()
        for ((key, arg) in mapOf("source_sha" to "sourceSha", "run_id" to "runId", "run_attempt" to "runAttempt",
            "app_apk_sha256" to "appApkSha256", "test_apk_sha256" to "testApkSha256"))
            put(key, requireNotNull(args.getString(arg)) { "缺少配置验收来源 $arg" })
    }
    fun context(app: OreachApplication): JSONObject {
        val state = app.media.state.value
        val auth = requireNotNull(state.authorization)
        return JSONObject().put("session_id", auth.sessionId).put("media_id", state.mediaId)
            .put("generation", state.generation).put("authorization_generation", auth.generation.toString())
            .put("profile_id", auth.profileId).put("peer_device_id", auth.peerDeviceId)
            .put("peer_public_key", auth.peerPublicKey).put("role", if (state.host) "host" else "client")
    }
    fun preference(value: StreamPreference): JSONObject = JSONObject().put("revision", value.revision)
        .put("width", value.width).put("height", value.height).put("fps", value.fps).put("bitrate_kbps", value.bitrateKbps)
    fun save(role: String, attempt: String, value: JSONObject) {
        val registry = InstrumentationRegistry.getInstrumentation()
        val directory = File(registry.targetContext.filesDir, "media-evidence/app").apply { mkdirs() }
        value.put("binding", binding()).put("attempt", attempt)
            .put("case", InstrumentationRegistry.getArguments().getString("streamCase"))
        File(directory, "stream-configuration-$role-$attempt.json").writeText(value.toString(2))
    }
}
