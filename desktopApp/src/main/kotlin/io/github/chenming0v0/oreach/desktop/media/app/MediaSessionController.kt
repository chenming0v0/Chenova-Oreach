// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.desktop.DesktopDiagnostics
import io.github.chenming0v0.oreach.domain.MediaInputBarrier
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.domain.StreamPreference
import io.github.chenming0v0.oreach.domain.StreamResolution
import io.github.chenming0v0.oreach.desktop.media.shared.WindowsStreamCapabilities
import io.github.chenming0v0.oreach.desktop.media.client.*
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationPhase
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationView
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import java.awt.Canvas
import java.nio.file.Path
import kotlinx.coroutines.*
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal class MediaSessionController(
    private val backend: MediaBackend, private val library: Path, private val scope: CoroutineScope,
    private val inputBarrier: MediaInputBarrier? = null,
) {
    var identity by mutableStateOf("")
        private set
    var capabilities by mutableStateOf<JsonObject?>(null)
        private set
    var authorization by mutableStateOf<MediaAuthorizationView?>(null)
        private set
    var observation by mutableStateOf(MediaObservation())
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var stopping by mutableStateOf(false)
        private set
    var lifecycle by mutableStateOf<DesktopMediaLifecycle?>(null)
        private set
    private var canvas: Canvas? = null
    private var target: MediaTarget? = null
    private var authorizationId: ULong? = null
    private var beginJob: Job? = null
    private var polling: Job? = null
    private val startGate = Mutex()
    private val stopGate = Mutex()
    private var selectedOptions = ""
    private var width = 1280
    private var height = 720

    fun fail(error: Throwable) {
        val detail = (error as? io.github.chenming0v0.oreach.ffi.EngineException.Failure)?.detail
        notice = detail?.let { runCatching { jsonObject(it)["error"]?.jsonObject?.text("detail") }.getOrNull() }
            ?: DesktopDiagnostics.message(error)
    }
    suspend fun load() {
        try {
            identity = jsonObject(backend.request("info", "{}")).getValue("public_key").jsonPrimitive.content
            capabilities = jsonObject(backend.request("media.capabilities", "{\"schema_version\":1}"))
        } catch (e: Exception) { fail(e) }
    }
    fun begin(role: PlatformMediaRole, peer: String, confirmed: Boolean, invitation: String, advertise: String, options: String) {
        if (busy || stopping || authorizationId != null) return
        check(confirmed) { "请先核对设备身份并确认本次授权。" }
        busy = true; notice = null; observation = MediaObservation(); selectedOptions = options
        beginJob = scope.launch {
            try {
                val id = backend.begin(role, peer.trim(), confirmed,
                    invitation.trim().takeIf { role == PlatformMediaRole.CLIENT },
                    advertise.trim().takeIf { role == PlatformMediaRole.HOST && it.isNotEmpty() })
                authorizationId = id
                if (!stopping) polling = scope.launch { pollAuthorization(id) }
            } catch (e: Exception) { fail(e); busy = false }
        }
    }
    private suspend fun pollAuthorization(id: ULong) {
        try {
            while (!stopping) {
                val status = backend.authorization(id)
                authorization = status
                when (status.phase) {
                    MediaAuthorizationPhase.READY -> {
                        if (status.role == PlatformMediaRole.HOST) start(null) else prepareCanvas()
                        pollMedia()
                        return
                    }
                    MediaAuthorizationPhase.FAILED, MediaAuthorizationPhase.CANCELLED -> {
                        notice = status.failure ?: "本次连接已取消。"; busy = false; return
                    }
                    else -> delay(100)
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { fail(e); busy = false }
    }
    private suspend fun prepareCanvas() {
        val offer = jsonObject(backend.offer())
        check(offer.text("session_id") == authorization?.sessionId) { "收到的画面邀请不属于本次批准。" }
        val display = offer.getValue("display").jsonObject
        width = display.getValue("width").jsonPrimitive.int
        height = display.getValue("height").jsonPrimitive.int
        val local = jsonObject(backend.request("media.capabilities", "{\"schema_version\":1}"))
        val capability = WindowsStreamCapabilities.fromOffer(offer, local, requireNotNull(authorization?.sessionId), System.currentTimeMillis())
        val preference = StreamConfigurationPolicy.resolve(StreamPreference(), StreamResolution(width, height), capability)
        StreamConfigurationPolicy.validateForStart(preference, capability)?.let { error(it) }
        selectedOptions = StreamConfigurationPolicy.options(preference, jsonObject(selectedOptions).text("audio") == "stereo")
        val registry = DesktopMediaRegistry(library, backend.token().toLong())
        lifecycle = DesktopMediaLifecycle(registry, ::stopAndAwaitClosed,
            { id -> scope.launch { try { start(id.toULong()) } catch (e: Exception) { fail(e) } } }, ::fail)
    }
    fun rememberCanvas(value: Canvas): DesktopInputMapper? { canvas = value; return null }
    private suspend fun start(surface: ULong?) = startGate.withLock {
        if (stopping || target != null) return@withLock
        withContext(NonCancellable) {
            val accepted = backend.start(requireNotNull(authorizationId), selectedOptions, surface)
            val active = MediaTarget.accepted(accepted)
            target = active
            if (surface != null) {
                withContext(Dispatchers.Swing) {
                    val mapper = DesktopInputMapper(requireNotNull(canvas), active.id, active.generation, width, height,
                        { body -> verifyInputAccepted(body, backend.request("media.input", body)) },
                        { failure -> scope.launch { fail(failure); runCatching { stop() } } },
                        { observation.firstFrame && observation.phase == "streaming" && !stopping }, inputBarrier)
                    lifecycle?.activateInput(mapper)
                }
            }
        }
    }
    private suspend fun pollMedia() {
        while (!stopping) {
            val active = target
            if (active != null) {
                val events = jsonObject(backend.request("media.events", buildJsonObject {
                    put("schema_version", 1); put("after_seq", JsonPrimitive(observation.after)); put("max", 64)
                }.toString()))
                observation = observation.events(events, active)
                // 每轮读取当前snapshot，同时覆盖事件gap与Closed终态保留。
                val snapshot = jsonObject(backend.request("media.snapshot", active.json()))
                observation = observation.snapshot(snapshot)
                val reception = (snapshot["statistics"] as? JsonObject)?.get("reception") as? JsonObject
                if (reception != null) {
                    val w = reception["width"]?.jsonPrimitive?.intOrNull
                    val h = reception["height"]?.jsonPrimitive?.intOrNull
                    if (w != null && h != null && w in 1..32767 && h in 1..32767) {
                        lifecycle?.input?.setPresentation(w, h, reception["local_cursor"] == JsonPrimitive(true))
                    }
                }
                if (observation.phase == "closed") { busy = false; return }
            }
            delay(100)
        }
    }
    suspend fun stop() = stopGate.withLock {
        stopping = true
        try {
            beginJob?.join()
            polling?.cancelAndJoin()
            // start返回的真实ID入账后才开始关闭；取消不丢弃已接受操作的结果。
            startGate.withLock { }
            val view = lifecycle
            if (view != null) view.close() else stopAndAwaitClosed()
            lifecycle = null; canvas = null; target = null
            authorizationId = null; authorization = null
            busy = false; observation = observation.copy(phase = "closed")
        } catch (e: Exception) { fail(e); throw e } finally { stopping = false }
    }
    private suspend fun stopAndAwaitClosed() {
        val active = target
        if (active != null) {
            backend.request("media.stop", active.json())
            withTimeout(10_000) {
                while (true) {
                    observation = observation.snapshot(jsonObject(backend.request("media.snapshot", active.json())))
                    if (observation.phase == "closed") break
                    delay(50)
                }
            }
        }
        authorizationId?.let { id ->
            backend.cancel(id)
            withTimeout(10_000) {
                while (true) {
                    try { backend.release(id); break } catch (e: Exception) {
                        if (!e.message.orEmpty().contains("busy")) throw e
                        delay(50)
                    }
                }
            }
        }
    }
    val canBegin: Boolean get() = !busy && !stopping && authorizationId == null
    val canStop: Boolean get() = busy || authorizationId != null || lifecycle != null
}
