// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope

internal class HostProtectionSecrets : SecretStore {
    val values = mutableMapOf<String, String>()
    var failWrites = false
    override fun read(key: String): String? = values[key]
    override fun write(key: String, value: String) {
        if (failWrites) error("保护偏好写入失败")
        values[key] = value
    }
    override fun delete(key: String) { values.remove(key) }
}

/** 复用媒体协议夹具，只暂停平台释放以观察 Closed 与资源交还之间的真实状态。 */
internal class HostProtectionFixture(
    scope: CoroutineScope,
    val secrets: HostProtectionSecrets = HostProtectionSecrets(),
    holdRelease: Boolean = false,
) {
    val engine = MediaTestEngine()
    val platform = MediaTestPort()
    val streamConfiguration = StreamConfigurationOwner()
    val releaseEntered = CompletableDeferred<Unit>()
    val allowRelease = CompletableDeferred<Unit>().apply { if (!holdRelease) complete(Unit) }
    private val port = object : MediaPlatformPort by platform {
        override val streamConfigurationPort: StreamConfigurationPort = streamConfiguration
        override suspend fun release(authorization: MediaAuthorization) {
            releaseEntered.complete(Unit)
            allowRelease.await()
            platform.release(authorization)
        }
    }
    val windows = mutableListOf<UiWindowAction>()
    val runtime = UiRuntime(
        engine, secrets, scope, mediaPlatform = port,
        window = UiWindowActions { windows += it; UiResult.Completed("窗口动作已执行") },
        clock = { 1_000_000 },
    )
    val dispatched = mutableListOf<UiAction>()
    val actions = object : UiActions by runtime {
        override suspend fun dispatch(action: UiAction): UiResult {
            dispatched += action
            return runtime.dispatch(action)
        }
    }

    suspend fun loadProtection() {
        runtime.protection.load()
        runtime.publish()
    }

    fun authorize(role: String = "host"): MediaAuthorization {
        engine.snapshot = if (role == "host") mediaSnapshot("host_active", role = role)
            else mediaSnapshot("streaming", frames = 1u, clock = 100u, role = role)
        val authorization = readMediaAuthorization(parseObject(mediaAuthorized(role)))
        runtime.media.authorized(authorization)
        return authorization
    }

    fun snapshot(): UiSnapshot {
        runtime.publish()
        return runtime.state.value
    }

    suspend fun close() {
        runtime.dispose()
        runtime.awaitDisposed()
    }
}
