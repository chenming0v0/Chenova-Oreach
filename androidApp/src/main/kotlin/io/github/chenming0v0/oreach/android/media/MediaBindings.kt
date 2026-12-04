// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.content.Context
import android.util.Base64
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.android.NativeEnginePort
import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationPhase
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import org.json.JSONObject
import io.github.chenming0v0.oreach.ffi.Engine
import io.github.chenming0v0.oreach.ffi.PlatformMediaSecrets
import java.io.File

/** 仅本机应用初始化可提供库路径；正式会话消费同Engine已批准的route。 */
class MediaBindings(private val context: Context, private val native: NativeEnginePort, secrets: SecretStore) {
    private var configured: Engine? = null
    private val secure = object : PlatformMediaSecrets {
        private fun checked(key: String): String {
            require(Regex("(profile|tailnet)/[A-Za-z0-9_-]+/gamestream/v1/.+").matches(key)) { "媒体密钥命名空间不正确" }
            return key
        }
        override fun read(key: String): ByteArray? = secrets.read(checked(key))?.let { Base64.decode(it, Base64.NO_WRAP) }
        override fun write(key: String, value: ByteArray) = secrets.write(checked(key), Base64.encodeToString(value, Base64.NO_WRAP))
        override fun remove(key: String) = secrets.delete(checked(key))
    }
    @Synchronized fun configure() = native.call { engine ->
        if (configured !== engine) {
            val directory = File(context.noBackupFilesDir, "media-v1").apply { check(isDirectory || mkdirs()) }
            engine.configurePlatformAndroid(io.github.chenming0v0.oreach.android.AndroidNativePaths.mediaDirectory(context), directory.absolutePath, secure)
            configured = engine
        }
    }
    internal fun binding(auth: MediaAuthorization) = auth.androidBinding()
    // Rust从同Engine识别真实来源；Tailnet不借用Ornova profile或公钥创建授权。
    fun takeRoute(auth: MediaAuthorization): ULong = native.call { it.androidMediaTakeRoute(binding(auth)) }
    fun status(id: ULong) = native.call { it.androidMediaStatus(id) }
    fun cancel(id: ULong) = native.call { it.androidMediaInterrupt(id) }
    fun release(id: ULong) = native.call { it.androidMediaRelease(id) }
    fun startMedia(id: ULong, options: String, surface: Long?): String = native.call { it.androidMediaStart(id, options, surface?.toULong()) }
    fun offer(): String = native.call { it.mediaOffer() }
    /** androidMediaIsAuthorized 仅接受录屏角色；客户端复用可信 offer 的 Rust 活 lease 校验。 */
    internal fun clientPlaybackAuthorized(id: ULong, auth: MediaAuthorization, mediaTarget: MediaTarget): Boolean = native.call { engine ->
        val view = engine.androidMediaStatus(id)
        if (view.phase != MediaAuthorizationPhase.READY || view.role != PlatformMediaRole.CLIENT ||
            view.sessionId != auth.sessionId || view.generation != auth.generation || view.peerDeviceId != auth.peerDeviceId) return@call false
        val snapshot = JSONObject(engine.request("media.snapshot", target(mediaTarget.mediaId.toLong(), mediaTarget.generation.toLong())))
        val context = snapshot.getJSONObject("context")
        if (snapshot.getString("role") != "client" || snapshot.getString("phase") != "streaming" ||
            context.getString("session_id") != auth.sessionId || context.getString("media_id").toULong() != mediaTarget.mediaId ||
            context.getString("generation").toULong() != mediaTarget.generation) return@call false
        // received_offer 在返回前执行 auth.lease.validate()，失效批准不能由缓存快照恢复。
        val offer = JSONObject(engine.mediaOffer())
        offer.getString("session_id") == auth.sessionId && offer.getString("generation").toULong() == auth.generation
    }
    fun authorized(id: ULong, media: Long, generation: Long): Boolean = native.call {
        it.androidMediaIsAuthorized(id, media.toULong(), generation.toULong(), it.platformToken())
    }
}
