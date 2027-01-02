// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.content.Context
import io.github.chenming0v0.oreach.android.media.host.input.HostInputRouter
import io.github.chenming0v0.oreach.android.media.host.input.HostInputEvent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import io.github.chenming0v0.oreach.android.media.host.capture.PrivilegedCapture
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import io.github.chenming0v0.oreach.media.host.EncoderSelection
import io.github.chenming0v0.oreach.media.host.HostNativeEvents
import io.github.chenming0v0.oreach.media.host.PlaybackCapture
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.concurrent.FutureTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** registry 借用本对象到 stopAndJoin 完成；所有 JNI 签名见 integration.md。 */
class HostCaptureBridge internal constructor(
    private val service: ProjectionService,
    private val projection: MediaProjection?,
    private val callbacks: ProjectionService.Callbacks,
    private val trace: ProjectionTrace,
    private val privileged: PrivilegedCapture? = null,
) : DisplayManager.DisplayListener {
    private val main = Handler(Looper.getMainLooper())
    private val live = AtomicBoolean(true)
    private val revoked = AtomicBoolean()
    private val consumed = AtomicBoolean()
    private val stopped = AtomicBoolean()
    private val projectionStopped = AtomicBoolean()
    @Volatile private var handle = 0L
    @Volatile private var media = 0L
    @Volatile private var generation = 0L
    @Volatile private var audio: PlaybackCapture? = null
    @Volatile private var display: VirtualDisplay? = null
    @Volatile private var virtualDisplayCreations = 0
    @Volatile private var geometryRevision = 0L
    @Volatile private var bootstrapEncoderInstance = 0L
    @Volatile private var initialDisplayIdentity = 0
    @Volatile private var initialDisplayId = -1
    private val displayManager = service.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val initialDisplay = DisplayMetrics().also { displayManager.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it) }
    @Volatile private var displayWidth = initialDisplay.widthPixels
    @Volatile private var displayHeight = initialDisplay.heightPixels
    @Volatile private var densityDpi = initialDisplay.densityDpi
    @Volatile private var sourceRefreshRate = displayManager.getDisplay(Display.DEFAULT_DISPLAY).mode.refreshRate
    @Volatile private var rotation = displayManager.getDisplay(Display.DEFAULT_DISPLAY).rotation
    // API34+ 的捕获区域只能由系统 resize 回调确认；不能先把显示尺寸当作捕获尺寸开放输入。
    @Volatile private var captureWidth = if (projection != null && Build.VERSION.SDK_INT >= 34) 0 else displayWidth
    @Volatile private var captureHeight = if (projection != null && Build.VERSION.SDK_INT >= 34) 0 else displayHeight
    private val initialGeometryReady = CountDownLatch(if (projection != null && Build.VERSION.SDK_INT >= 34) 1 else 0)
    @Volatile private var resizeCallbacks = 0
    @Volatile private var inputRequested = false
    @Volatile private var streamInputPaused = false
    @Volatile private var inputActivated = false
    @Volatile private var inputMappable = false
    @Volatile private var inputAvailable = false
    @Volatile private var inputDetail = "本次以仅观看模式共享。"
    @Volatile private var audioRequested = false
    private val input = HostInputRouter({ isAuthorized() }) { detail -> HostNativeEvents.inputFailure(handle, detail) }
    private val stream: CaptureStreamConfiguration = CaptureStreamConfiguration(::isAuthorized, { input.pauseAndJoin() },
        detach = { onMain { check(isAuthorized()); attachSurface(null, stream.installed!!.width, stream.installed!!.height) } },
        attach = { surface, width, height -> onMain {
            check(isAuthorized())
            attachSurface(surface, width, height)
            if (!isAuthorized()) { attachSurface(null, width, height); error("capture_revoked: 新编码器附着已取消") }
        } },
        publishGeometry = { onMain {
            check(isAuthorized())
            // 重配期间的旋转会延迟镜像更新；先应用最新来源尺寸，再恢复输入。
            resizeCurrentDisplay()
            check(isAuthorized())
            streamInputPaused = false
            updateInputMapping()
        } },
        revoke = { revoke("failed") },
        observeStage = ::configurationStage)
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            projectionStopped.set(true)
            trace.record("projection_on_stop")
            revoke("capture_revoked")
        }
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (!live.get() || width <= 0 || height <= 0) return
            val changed = captureWidth != width || captureHeight != height
            captureWidth = width
            captureHeight = height
            resizeCallbacks++
            initialGeometryReady.countDown()
            if (changed) { updateInputMapping(); resizeCurrentDisplay() }
        }
    }
    internal fun registerCallback() {
        projection?.registerCallback(callback, main)
        privileged?.onFailure { revoke("capture_revoked") }
        displayManager.registerDisplayListener(this, main)
    }
    fun eventsType(): Class<*> = HostNativeEvents::class.java
    fun isAuthorized(): Boolean = live.get() && !stopped.get() &&
        callbacks.isSessionAuthorized(this, media, generation)
    fun capabilitiesForPreparation(): String {
        check(isAuthorized() && !consumed.get()) { "录屏授权已撤销或消费" }
        return CapturePreparation.capabilities(service, currentMetrics(), rotation, sourceRefreshRate, input.kind,
            privileged != null, privileged?.audioAvailable)
    }
    internal fun prepareAudio(requested: Boolean): Boolean = if (privileged != null) {
        check(isAuthorized()) { "截屏授权已失效" }
        requested && privileged.prepareAudio()
    } else requested

    @Synchronized fun prepare(nativeHandle: Long, mediaId: Long, newGeneration: Long, systemAudio: Boolean, allowInput: Boolean): String {
        check(Looper.myLooper() != Looper.getMainLooper()) { "prepare 必须在媒体管理线程执行" }
        check(live.get() && !stopped.get() && consumed.compareAndSet(false, true)) { "录屏授权只能使用一次" }
        handle = nativeHandle; media = mediaId; generation = newGeneration
        check(isAuthorized()) { "录屏授权与媒体上下文不匹配" }
        audioRequested = systemAudio
        val size = CapturePreparation.encoderForDisplay(displayWidth, displayHeight).first
        // Probe exact hardware codec/mode pairs before bootstrap occupies the device encoder.
        val codecEnvelope = EncoderSelection.probedEnvelopes(size.width, size.height, sourceRefreshRate)
        val initial = stream.bootstrap(handle, size)
        val codec = initial.encoder
        bootstrapEncoderInstance = codec.instanceId()
        trace.record("bootstrap", stream.observation())
        val surface = requireNotNull(codec.inputSurface())
        check(isAuthorized()) { "录屏授权已撤销" }
        onMain {
            check(isAuthorized())
            if (privileged != null) {
                trace.record("privileged_mirror_create_call")
                privileged.attach(surface, initial.width, initial.height, densityDpi, displayWidth, displayHeight)
                trace.record("privileged_mirror_create_return")
            } else {
                trace.record("create_virtual_display_call")
                display = requireNotNull(projection).createVirtualDisplay("Oreach Android Screen", initial.width, initial.height,
                    densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main)
                check(display != null)
                virtualDisplayCreations++
                initialDisplayIdentity = System.identityHashCode(display)
                initialDisplayId = requireNotNull(display).display.displayId
                trace.record("create_virtual_display_return", JSONObject().put("virtual_display_identity", initialDisplayIdentity)
                    .put("virtual_display_id", initialDisplayId))
            }
        }
        if (allowInput) initialGeometryReady.await(2, TimeUnit.SECONDS)
        if (systemAudio && projection != null) {
            val capture = PlaybackCapture()
            if (capture.start(service, projection)) {
                audio = capture
            } else {
                trace.record("playback_capture_unavailable_muted")
                audio = null
            }
        }
        onMain {
            check(isAuthorized())
            inputRequested = allowInput
            inputMappable = geometryMappable(geometry())
            inputAvailable = input.activate(media, generation, geometry(), allowInput && inputMappable)
            inputActivated = true
            updateInputMapping()
        }
        input.awaitReady()
        return JSONObject().apply {
            put("compiled", true); put("available", true); put("reason", JSONObject.NULL); put("max_sessions", 1)
            put("permissions", JSONArray().put(JSONObject().put("name", "media_projection").put("state", if (privileged == null) "granted" else "not_required"))
                .put(JSONObject().put("name", "record_audio").put("state", when {
                    hasAudio() -> "granted"
                    audioRequested && Build.VERSION.SDK_INT >= 29 -> "denied"
                    Build.VERSION.SDK_INT < 29 -> "not_required"
                    else -> "not_required"
                }))
                .apply { val permissions = input.permissions(); for (index in 0 until permissions.length()) put(permissions.get(index)) })
            put("codecs", codecEnvelope)
            put("input", input.capabilities(inputAvailable))
            put("audio", JSONObject().put("playback", false).put("system_capture", hasAudio())
                .put("modes", JSONArray().put("muted").apply { if (hasAudio()) put("stereo") })
                .put("sample_rates", JSONArray().apply { if (hasAudio()) put(48000) }))
            put("displays", JSONArray().put(JSONObject().put("display_id", "android-default").put("name", "Android Screen")
                .put("x", 0).put("y", 0).put("width", displayWidth).put("height", displayHeight)
                .put("rotation_degrees", rotation * 90)
                .put("scale_milli", (densityDpi * 1000.0 / DisplayMetrics.DENSITY_DEFAULT).toInt())
                .put("virtual_display", false).put("input_mappable", inputMappable)))
        }.toString()
    }
    private fun stopProjection() {
        if (projectionStopped.compareAndSet(false, true)) {
            if (projection != null) { trace.record("projection_stop_call"); projection.stop() }
            else privileged?.close()
        }
    }
    /** 云端 instrumentation 调用真实 Android stop API，验证框架 onStop 回调和owner回收。 */
    internal fun stopProjectionForVerification() {
        check(live.get() && !stopped.get()) { "录屏授权已结束" }
        stopProjection()
    }
    fun capabilityObservation(): String = JSONObject().apply {
        put("sdk", Build.VERSION.SDK_INT)
        put("default_display_requested", true)
        put("resize_callbacks", resizeCallbacks)
        put("capture_width", captureWidth); put("capture_height", captureHeight)
        put("display_width", displayWidth); put("display_height", displayHeight)
        put("rotation_degrees", rotation * 90)
        put("input_mappable", inputMappable); put("input_available", inputAvailable)
        put("input_detail", inputDetail)
        put("audio_requested", audioRequested); put("audio_capture", hasAudio())
        put("source_refresh_rate", sourceRefreshRate)
        put("projection_identity", projection?.let { System.identityHashCode(it) } ?: JSONObject.NULL)
        put("capture_backend", if (privileged != null) "privileged" else "media_projection")
        put("capture_trace_id", trace.id); put("system_trace", trace.snapshot())
        put("virtual_display_creations", virtualDisplayCreations)
        put("virtual_display_identity", display?.let { System.identityHashCode(it) } ?: JSONObject.NULL)
        put("virtual_display_id", display?.display?.displayId ?: JSONObject.NULL)
        put("geometry_revision", geometryRevision)
        put("initial_virtual_display_identity", initialDisplayIdentity)
        put("initial_virtual_display_id", initialDisplayId)
        put("bootstrap_encoder_instance", bootstrapEncoderInstance)
        put("stream", stream.observation())
        stream.installed?.let { current ->
            put("mode_evidence", EncoderSelection.modes(current.encoder.codecInfo(), current.encoder.codec(), current.width, current.height, sourceRefreshRate, current.fps))
        }
    }.toString()
    @Synchronized fun configureStream(width: Int, height: Int, fps: Int, encoderBitrateKbps: Int, codec: String): String {
        trace.record("configure_request", JSONObject().put("width", width).put("height", height).put("fps", fps)
            .put("encoder_bitrate_kbps", encoderBitrateKbps).put("codec", codec).put("media_id", media).put("generation", generation))
        val result = JSONObject(stream.configure(width, height, fps, encoderBitrateKbps, sourceRefreshRate, codec))
            .put("capture_trace_id", trace.id)
        trace.record("configure_return", result)
        return result.toString()
    }
    @Synchronized fun armStreamChange(permitId: String, expectedConfigRevision: Long): Boolean {
        check(isAuthorized())
        return stream.armReconfigure(permitId, expectedConfigRevision).also { armed ->
            if (armed) trace.record("stream_change_armed", JSONObject().put("permit_id", permitId)
                .put("from_config_revision", expectedConfigRevision))
        }
    }
    @Synchronized fun configurePreparedStream(permitId: String, width: Int, height: Int, fps: Int, encoderBitrateKbps: Int, codec: String): String {
        trace.record("prepared_configure_request", JSONObject().put("permit_id", permitId)
            .put("width", width).put("height", height).put("fps", fps).put("encoder_bitrate_kbps", encoderBitrateKbps).put("codec", codec))
        val result = JSONObject(stream.configurePrepared(permitId, width, height, fps, encoderBitrateKbps, sourceRefreshRate, codec))
            .put("capture_trace_id", trace.id)
        trace.record("prepared_configure_return", result)
        return result.toString()
    }
    fun streamObservation(): String = stream.observation().put("capture_trace_id", trace.id).toString()
    private fun configurationStage(stage: String) {
        trace.record(stage, stream.observation())
        configurationObserverForVerification?.invoke(this, stage)
    }
    fun readVideo(destination: ByteBuffer, metadata: LongArray): Int = stream.read(destination, metadata)
    fun requestSyncFrame() = stream.requestSyncFrame()
    fun setBitrate(value: Int) = stream.setBitrate(value)
    private fun hasAudio() = audio != null || privileged?.audioAvailable == true
    fun readAudio(destination: ByteBuffer, frames: Int): Int = privileged?.readAudio(destination, frames) ?: audio?.read(destination, frames) ?: -1
    fun input(mediaId: Long, epoch: Long, kind: Int, x: Double, y: Double, action: Int,
              pointerId: Long, keyCode: Int, modifiers: Int, flags: Int, pressure: Double, text: ByteArray): Boolean =
        isAuthorized() && input.enqueue(mediaId, epoch, HostInputEvent(kind, x, y, action, pointerId, keyCode, modifiers, flags, pressure, text))
    fun releaseInput() {
        streamInputPaused = true
        input.pauseAndJoin()
    }
    fun interrupt() {
        live.set(false)
        // 镜像与输入共用特权进程；先停止屏幕源，再允许输入后端销毁该进程。
        privileged?.close()
        input.release()
        stream.interrupt()
        audio?.interrupt()
    }
    internal fun revoke(reason: String) {
        if (!revoked.compareAndSet(false, true)) return
        interrupt()
        callbacks.onRevoked(this, reason)
        val owner = handle
        if (owner != 0L) HostNativeEvents.stop(owner, reason)
        else Thread({ stopAndJoin() }, "oreach-unused-projection").start()
    }
    @Synchronized fun stopAndJoin() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "stopAndJoin 不能阻塞主线程" }
        if (stopped.get()) return
        interrupt()
        stream.joinDrain()
        input.releaseAndJoin()
        // 原生 video/audio session 已 join，之后释放 VirtualDisplay、Surface、Codec、Projection。
        onMain { display?.surface = null; display?.release(); display = null }
        audio?.close(); audio = null
        stream.releaseCodecs()
        onMain {
            displayManager.unregisterDisplayListener(this)
            projection?.unregisterCallback(callback)
            stopProjection()
            service.finished(this)
        }
        handle = 0
        stopped.set(true)
        trace.record("capture_closed")
        if (revoked.compareAndSet(false, true)) callbacks.onRevoked(this, "user")
    }
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(block)
        check(main.post(task))
        return task.get()
    }
    override fun onDisplayAdded(displayId: Int) = Unit
    override fun onDisplayRemoved(displayId: Int) { if (displayId == Display.DEFAULT_DISPLAY) revoke("capture_revoked") }
    override fun onDisplayChanged(displayId: Int) {
        if (displayId != Display.DEFAULT_DISPLAY) return
        val current = displayManager.getDisplay(displayId)
        if (current == null) { revoke("capture_revoked"); return }
        val size = DisplayMetrics().also { current.getRealMetrics(it) }
        if (size.widthPixels <= 0 || size.heightPixels <= 0) return
        val changed = size.widthPixels != displayWidth || size.heightPixels != displayHeight ||
            size.densityDpi != densityDpi || current.rotation != rotation || current.mode.refreshRate != sourceRefreshRate
        if (!changed) return
        displayWidth = size.widthPixels; displayHeight = size.heightPixels
        densityDpi = size.densityDpi; rotation = current.rotation; sourceRefreshRate = current.mode.refreshRate
        if (privileged != null) {
            captureWidth = displayWidth; captureHeight = displayHeight
        } else if (Build.VERSION.SDK_INT >= 34 && (captureWidth != displayWidth || captureHeight != displayHeight)) {
            captureWidth = 0; captureHeight = 0
        } else if (Build.VERSION.SDK_INT < 34) {
            captureWidth = displayWidth; captureHeight = displayHeight
        }
        resizeCurrentDisplay()
        updateInputMapping()
    }

    internal companion object {
        @Volatile var configurationObserverForVerification: ((HostCaptureBridge, String) -> Unit)? = null
    }
    private fun currentMetrics(): DisplayMetrics = DisplayMetrics().also { displayManager.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it) }
    private fun geometry(): CaptureGeometry {
        val current = stream.installed
        return CaptureGeometry(current?.width ?: EncoderSelection.DEFAULT_WIDTH, current?.height ?: EncoderSelection.DEFAULT_HEIGHT,
            captureWidth, captureHeight, displayWidth, displayHeight, rotation, geometryRevision, aspectFit = privileged != null)
    }
    private fun geometryMappable(value: CaptureGeometry) = DisplayInputGeometry.isMappable(Build.VERSION.SDK_INT, value)
    private fun resizeCurrentDisplay() {
        if (!live.get() || stream.reconfiguring) return
        stream.installed?.let {
            try {
                if (privileged != null) privileged.attach(it.encoder.inputSurface(), it.width, it.height, densityDpi, displayWidth, displayHeight)
                else display?.resize(it.width, it.height, densityDpi)
            } catch (_: Exception) { revoke("capture_revoked") }
        }
    }
    private fun attachSurface(surface: android.view.Surface?, width: Int, height: Int) {
        if (privileged != null) privileged.attach(surface, width, height, densityDpi, displayWidth, displayHeight)
        else requireNotNull(display).apply { resize(width, height, densityDpi); this.surface = surface }
    }
    private fun mappingFailureDetail(): String = when {
        captureWidth != displayWidth || captureHeight != displayHeight ->
            "捕获区域尺寸与默认显示不一致，无法可靠映射；输入已禁用，画面仍可观看。"
        Build.VERSION.SDK_INT < 32 ->
            "当前显示宽高比与协商视频不一致，无法可靠映射；输入已禁用，画面仍可观看。"
        else -> "系统未能确认当前显示区域，无法可靠映射；输入已禁用，画面仍可观看。"
    }
    private fun updateInputMapping() {
        if (!inputActivated || !live.get() || stream.reconfiguring || streamInputPaused) return
        geometryRevision++
        val value = geometry()
        val mappable = geometryMappable(value)
        val available = input.updateGeometry(media, generation, value, inputRequested && mappable)
        val detail = when {
            !inputRequested -> "本次以仅观看模式共享。"
            !mappable -> mappingFailureDetail()
            !available -> "输入权限未就绪；请在设置中准备 Shizuku 或无障碍。"
            else -> "默认显示坐标已映射，${input.kind.label}输入可用。"
        }
        val changed = inputAvailable != available || inputMappable != mappable
        inputMappable = mappable; inputAvailable = available; inputDetail = detail
        if (changed && inputRequested) callbacks.onInputMappingChanged(this, available, detail)
    }
}
