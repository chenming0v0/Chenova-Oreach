// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ffi.*
import io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*

internal fun streamCodec(width: Int = 1280, height: Int = 720, fps: Int = 30,
    implementation: String = "libx264 [software]", codec: String = "h264", depth: Int = 8) = buildJsonObject {
    put("codec", codec); put("max_width", width); put("max_height", height); put("max_fps", fps)
    put("bit_depths", JsonArray(listOf(JsonPrimitive(depth)))); put("hdr", false)
    put("hardware", false); put("implementation", implementation)
}

/** 仅控制等待与回收交错；所有媒体响应是fixture，不构成真实媒体成功证据。 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SharedMediaFixture(scope: TestScope) {
    val auth = MediaAuthorization("route", "profile", "session", "peer", "public-key", MediaRole.Client, 1u, 999999)
    val calls = mutableListOf<String>()
    val backend = Backend()
    val surface = Surface()
    // 与生产（DesktopWindow.applicationScope）一致：应用级作用域带SupervisorJob，
    // 单次启动失败只交给start()的调用者，不能取消应用或测试的作用域。
    private val applicationScope = CoroutineScope(
        scope.backgroundScope.coroutineContext + SupervisorJob(scope.backgroundScope.coroutineContext[Job]))
    val port = WindowsMediaPlatformPort(backend, SharedSurfaceFactory { _, _, stop, _, failure ->
        calls += "create-surface"; surface.stop = stop; surface.failure = failure; surface.disposed = false; surface
    }, applicationScope, StandardTestDispatcher(scope.testScheduler),
        hostDisplayChooser = { choices -> choices.firstOrNull { !it.virtual } })
    val accepted get() = """{"schema_version":1,"operation_id":5,"media_id":${target.mediaId},"generation":${target.generation}}"""
    val target get() = MediaTarget(backend.mediaId, backend.currentAuth.generation)
    suspend fun start(role: MediaRole = MediaRole.Client): String { port.load(); return port.start(auth.copy(role = role)) }
    fun playing() = MediaUiState(authorization = auth, target = target, phase = MediaPhase.Streaming, firstFrame = true)
    inner class Backend : SharedMediaBackend {
        var takeoverGate: CompletableDeferred<Unit>? = null
        var startGate: CompletableDeferred<Unit>? = null
        var offerGate: CompletableDeferred<Unit>? = null
        var capabilityGate: CompletableDeferred<Unit>? = null
        var startFailure: String? = null
        var mediaId = 18446744073709551614uL
        var hostCodecs = listOf(streamCodec())
        var clientCodecs = listOf(streamCodec(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, "moonlight-ffmpeg-h264"))
        var clientAvailable = true
        var hostAvailable = true
        var hostReason: JsonElement = JsonNull
        var capabilityFailure: String? = null
        var playback = true
        var offerSessionId: String? = null
        val submittedOptions = mutableListOf<String>()
        var releaseBusy = false
        var stopBusy = false
        var ready = true
        var currentAuth = auth
        val volumeCalls = mutableListOf<Pair<MediaTarget, Int>>()
        var virtualDisplayId = "\\\\.\\DISPLAY9"
        var startedOptions = ""
        var stereoCapture = true
        var displaySize: Pair<Int, Int>? = null
        var displaysJson = """[{"display_id":"real-display","name":"Runner Display","virtual_display":false},{"display_id":"virtual-display","name":"Virtual Display Driver","virtual_display":true}]"""
        override suspend fun setVolume(authorizationId: ULong, target: MediaTarget, percent: Int) {
            calls += "volume:$authorizationId:$percent"; volumeCalls += target to percent
        }
        override suspend fun startVirtualDisplay(authorizationId: ULong, width: UInt, height: UInt, hz: UInt): String {
            calls += "virtual-display:$authorizationId:$width:$height:$hz"; return virtualDisplayId
        }
        override suspend fun takeover(authorization: MediaAuthorization): ULong {
            calls += "takeover"; currentAuth = authorization
            takeoverGate?.await(); return 17u
        }
        override suspend fun authorization(id: ULong) = MediaAuthorizationView(id,
            if (currentAuth.role == MediaRole.Client) PlatformMediaRole.CLIENT else PlatformMediaRole.HOST,
            if (ready) MediaAuthorizationPhase.READY else MediaAuthorizationPhase.PREPARING,
            null, currentAuth.sessionId, currentAuth.peerDeviceId, currentAuth.generation, 1024u, null)
        override suspend fun start(id: ULong, options: String, surface: ULong?): String {
            calls += "start:$id:$surface"; startedOptions = options; submittedOptions += options
            startGate?.await(); startFailure?.let { error(it) }; return accepted
        }
        override suspend fun cancel(id: ULong) { calls += "cancel:$id" }
        override suspend fun release(id: ULong) { calls += "release:$id"; check(!releaseBusy) { "busy" } }
        override suspend fun token(): ULong = 99u
        override suspend fun begin(role: PlatformMediaRole, peer: String, confirmed: Boolean, invitation: String?, advertise: String?): ULong = error("禁止正式入口重建邀请")
        override suspend fun offer(): String {
            offerGate?.await()
            val display = displaySize?.let { "\"display\":{\"width\":${it.first},\"height\":${it.second}}," }.orEmpty()
            val modes = if (stereoCapture) "[\"muted\",\"stereo\"]" else "[\"muted\"]"
            return """{"schema_version":1,"session_id":"${offerSessionId ?: currentAuth.sessionId}","generation":${currentAuth.generation},"role":"host",${display}"codecs":${JsonArray(hostCodecs)},"input":{"absolute_mouse":true,"mouse_buttons":true,"scroll":true,"raw_keyboard":true},"audio":{"system_capture":$stereoCapture,"modes":$modes}}"""
        }
        override suspend fun request(operation: String, payload: String): String {
            calls += operation
            if (operation == "media.capabilities") {
                capabilityGate?.await()
                capabilityFailure?.let { error(it) }
            }
            return when (operation) {
                "media.capabilities" -> """{"schema_version":1,"client":{"compiled":true,"available":$clientAvailable,"codecs":${JsonArray(clientCodecs)},"audio":{"playback":$playback,"modes":["muted","stereo"]}},"host":{"available":$hostAvailable,"reason":$hostReason,"audio":{"system_capture":true,"modes":["muted","stereo"]},"displays":$displaysJson}}"""
                "disconnect" -> """{"status":"idle"}"""
                "media.stop" -> accepted
                "media.snapshot" -> """{"schema_version":1,"context":{"media_id":${target.mediaId},"generation":${target.generation},"session_id":"${currentAuth.sessionId}","wire_media_id":27},"role":"${if (currentAuth.role == MediaRole.Client) "client" else "host"}","phase":"${if (stopBusy) "stopping" else "closed"}","operation":{"kind":"stop","state":"${if (stopBusy) "failed" else "succeeded"}"}}"""
                else -> error("unexpected: $operation")
            }
        }
    }
    inner class Surface : SharedMediaSurface {
        lateinit var stop: suspend () -> Unit
        var failure: (Throwable) -> Unit = {}
        var readyGate: CompletableDeferred<Unit>? = null
        var unregisterBusy = false
        var disposed = false
        var size: Pair<Int, Int>? = null
        var inputEnabled = false
        var onInput: suspend (Boolean) -> Unit = {}
        var active: () -> Boolean = { false }
        override suspend fun ready(): ULong { calls += "surface-ready"; readyGate?.await(); return 31u }
        override fun bind(target: MediaTarget, active: () -> Boolean) { calls += "bind:${target.mediaId}"; this.active = active }
        override fun geometry(width: Int, height: Int) { size = width to height }
        override suspend fun input(enabled: Boolean, options: RemoteSurfaceOptions?) { calls += "input:$enabled"; onInput(enabled); inputEnabled = enabled }
        override fun fullscreen(enabled: Boolean) { calls += "fullscreen:$enabled" }
        override fun show() { calls += "show" }
        override suspend fun close() {
            calls += "close-surface"; stop(); calls += "unregister"
            check(!unregisterBusy) { "busy" }; disposed = true; calls += "dispose"
        }
    }
}
