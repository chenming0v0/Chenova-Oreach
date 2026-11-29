// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.content.Context
import android.util.Base64
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.android.NativeEnginePort
import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.ffi.AndroidMediaRouteBinding
import io.github.chenming0v0.oreach.ffi.Engine
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import io.github.chenming0v0.oreach.ffi.PlatformMediaSecrets
import java.io.File

/** 仅本机应用初始化可提供库路径；正式会话消费同Engine已批准的route。 */
class MediaBindings(private val context: Context, private val native: NativeEnginePort, secrets: SecretStore) {
    private var configured: Engine? = null
    private val secure = object : PlatformMediaSecrets {
        private fun checked(key: String): String {
            require(Regex("profile/[A-Za-z0-9_-]+/gamestream/v1/.+").matches(key)) { "媒体密钥命名空间不正确" }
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
    internal fun binding(auth: MediaAuthorization) = AndroidMediaRouteBinding(auth.profileId, auth.routeId, auth.sessionId,
        auth.peerDeviceId, auth.peerPublicKey, if (auth.role == MediaRole.Host) PlatformMediaRole.HOST else PlatformMediaRole.CLIENT,
        auth.generation, "media_session")
    fun takeRoute(auth: MediaAuthorization): ULong = native.call { it.androidMediaTakeRoute(binding(auth)) }
    fun status(id: ULong) = native.call { it.androidMediaStatus(id) }
    fun cancel(id: ULong) = native.call { it.androidMediaInterrupt(id) }
    fun release(id: ULong) = native.call { it.androidMediaRelease(id) }
    fun startMedia(id: ULong, options: String, surface: Long?): String = native.call { it.androidMediaStart(id, options, surface?.toULong()) }
    fun offer(): String = native.call { it.mediaOffer() }
    fun authorized(id: ULong, media: Long, generation: Long): Boolean = native.call {
        it.androidMediaIsAuthorized(id, media.toULong(), generation.toULong(), it.platformToken())
    }
}
