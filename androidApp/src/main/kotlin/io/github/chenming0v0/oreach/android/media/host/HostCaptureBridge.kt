// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import io.github.chenming0v0.oreach.media.host.EncoderBridge
import io.github.chenming0v0.oreach.media.host.HostNativeEvents
import io.github.chenming0v0.oreach.media.host.PlaybackCapture
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean

/** registry 借用本对象到 stopAndJoin 完成；所有 JNI 签名见 integration.md。 */
class HostCaptureBridge internal constructor(
    private val service: ProjectionService,
    private val projection: MediaProjection,
    private val callbacks: ProjectionService.Callbacks,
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
    @Volatile private var encoder: EncoderBridge? = null
    @Volatile private var audio: PlaybackCapture? = null
    private var display: VirtualDisplay? = null
    private val displayManager = service.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val initialDisplay = DisplayMetrics().also { displayManager.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it) }
    @Volatile private var displayWidth = initialDisplay.widthPixels
    @Volatile private var displayHeight = initialDisplay.heightPixels
    @Volatile private var densityDpi = initialDisplay.densityDpi
    @Volatile private var rotation = displayManager.getDisplay(Display.DEFAULT_DISPLAY).rotation
    // API34+ 的捕获区域只能由系统 resize 回调确认；不能先把显示尺寸当作捕获尺寸开放输入。
    @Volatile private var captureWidth = if (Build.VERSION.SDK_INT >= 34) 0 else displayWidth
    @Volatile private var captureHeight = if (Build.VERSION.SDK_INT >= 34) 0 else displayHeight
    @Volatile private var resizeCallbacks = 0
    @Volatile private var inputRequested = false
    @Volatile private var inputActivated = false
    @Volatile private var inputMappable = false
    @Volatile private var inputAvailable = false
    @Volatile private var inputDetail = "本次未请求无障碍输入。"
    @Volatile private var audioRequested = false
    private val input = AccessibilityInputBridge({ isAuthorized() }) { detail -> HostNativeEvents.inputFailure(handle, detail) }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            projectionStopped.set(true)
            revoke("capture_revoked")
        }
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (!live.get() || width <= 0 || height <= 0) return
            captureWidth = width
            captureHeight = height
            resizeCallbacks++
            updateInputMapping()
        }
    }
    internal fun registerCallback() {
        projection.registerCallback(callback, main)
        displayManager.registerDisplayListener(this, main)
    }
    fun eventsType(): Class<*> = HostNativeEvents::class.java
    fun isAuthorized(): Boolean = live.get() && !stopped.get() &&
        callbacks.isSessionAuthorized(this, media, generation)
    fun capabilitiesForPreparation(): String {
        check(isAuthorized() && !consumed.get()) { "录屏授权已撤销或消费" }
        return CapturePreparation.capabilities(service, currentMetrics(), rotation)
    }
    @Synchronized fun prepare(nativeHandle: Long, mediaId: Long, newGeneration: Long, systemAudio: Boolean, allowInput: Boolean): String {
        check(Looper.myLooper() != Looper.getMainLooper()) { "prepare 必须在媒体管理线程执行" }
        check(live.get() && !stopped.get() && consumed.compareAndSet(false, true)) { "录屏授权只能使用一次" }
        handle = nativeHandle; media = mediaId; generation = newGeneration
        check(isAuthorized()) { "录屏授权与媒体上下文不匹配" }
        audioRequested = systemAudio
        val codec = EncoderBridge(handle)
        encoder = codec
        val surface = codec.configure()
        check(isAuthorized()) { "录屏授权已撤销" }
        onMain {
            check(isAuthorized())
            display = projection.createVirtualDisplay("Oreach Android Screen", EncoderBridge.WIDTH, EncoderBridge.HEIGHT,
                densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main)
            check(display != null)
        }
        if (systemAudio) {
            val capture = PlaybackCapture()
            if (!capture.start(service, projection)) throw IllegalStateException("系统播放音频捕获不可用")
            audio = capture
        }
        inputRequested = allowInput
        inputActivated = true
        inputMappable = geometryMappable()
        inputAvailable = allowInput && input.activate(media, generation, captureWidth, captureHeight,
            displayWidth, displayHeight, inputMappable)
        inputDetail = when {
            !allowInput -> "本次未请求无障碍输入。"
            !inputMappable -> mappingFailureDetail()
            !inputAvailable -> "请在系统设置启用无障碍服务；画面仍可观看。"
            else -> "默认显示坐标已映射，无障碍输入可用。"
        }
        if (allowInput) callbacks.onInputMappingChanged(this, inputAvailable, inputDetail)
        return JSONObject().apply {
            put("compiled", true); put("available", true); put("reason", JSONObject.NULL); put("max_sessions", 1)
            put("permissions", JSONArray().put(JSONObject().put("name", "media_projection").put("state", "granted"))
                .put(JSONObject().put("name", "record_audio").put("state", when {
                    audio != null -> "granted"
                    audioRequested && Build.VERSION.SDK_INT >= 29 -> "denied"
                    Build.VERSION.SDK_INT < 29 -> "unsupported"
                    else -> "not_requested"
                }))
                .put(JSONObject().put("name", "accessibility").put("state", if (inputAvailable) "granted" else "required")))
            put("codecs", JSONArray().put(JSONObject().put("codec", "h264").put("max_width", 1280).put("max_height", 720)
                .put("max_fps", 30).put("bit_depths", JSONArray().put(8)).put("hdr", false)
                .put("hardware", codec.hardware()).put("implementation", codec.name())))
            put("input", input.capabilities(inputAvailable))
            put("audio", JSONObject().put("playback", false).put("system_capture", audio != null)
                .put("modes", JSONArray().put("muted").apply { if (audio != null) put("stereo") })
                .put("sample_rates", JSONArray().apply { if (audio != null) put(48000) }))
            put("displays", JSONArray().put(JSONObject().put("display_id", "android-default").put("name", "Android Screen")
                .put("x", 0).put("y", 0).put("width", displayWidth).put("height", displayHeight)
                .put("rotation_degrees", rotation * 90)
                .put("scale_milli", (densityDpi * 1000.0 / DisplayMetrics.DENSITY_DEFAULT).toInt())
                .put("virtual_display", false).put("input_mappable", inputMappable)))
        }.toString()
    }
    private fun stopProjection() {
        if (projectionStopped.compareAndSet(false, true)) projection.stop()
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
        put("audio_requested", audioRequested); put("audio_capture", audio != null)
    }.toString()
    fun readVideo(destination: ByteBuffer, metadata: LongArray): Int = encoder?.read(destination, metadata) ?: -1
    fun requestSyncFrame() { encoder?.requestSyncFrame() }
    fun setBitrate(value: Int) { encoder?.setBitrate(value) }
    fun readAudio(destination: ByteBuffer, frames: Int): Int = audio?.read(destination, frames) ?: -1
    fun input(mediaId: Long, epoch: Long, kind: Int, x: Double, y: Double, action: Int, text: ByteArray): Boolean =
        isAuthorized() && input.enqueue(mediaId, epoch, kind, x, y, action, text)
    fun releaseInput() = input.release()
    fun interrupt() {
        live.set(false)
        input.release()
        encoder?.interrupt()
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
        encoder?.joinDrain()
        input.releaseAndJoin()
        // 原生 video/audio session 已 join，之后释放 VirtualDisplay、Surface、Codec、Projection。
        onMain { display?.surface = null; display?.release(); display = null }
        audio?.close(); audio = null
        encoder?.releaseCodec(); encoder = null
        onMain {
            displayManager.unregisterDisplayListener(this)
            projection.unregisterCallback(callback)
            stopProjection()
            service.finished(this)
        }
        handle = 0
        stopped.set(true)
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
        val changed = size.widthPixels != displayWidth || size.heightPixels != displayHeight ||
            size.densityDpi != densityDpi || current.rotation != rotation
        if (!changed) return
        displayWidth = size.widthPixels; displayHeight = size.heightPixels
        densityDpi = size.densityDpi; rotation = current.rotation
        if (Build.VERSION.SDK_INT >= 34 && (captureWidth != displayWidth || captureHeight != displayHeight)) {
            captureWidth = 0; captureHeight = 0
        } else if (Build.VERSION.SDK_INT < 34) {
            captureWidth = displayWidth; captureHeight = displayHeight
        }
        updateInputMapping()
        // 编码尺寸保持720p；系统来源尺寸单独记录并用于坐标映射。
        display?.resize(EncoderBridge.WIDTH, EncoderBridge.HEIGHT, densityDpi)
    }

    private fun currentMetrics(): DisplayMetrics = DisplayMetrics().also { displayManager.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it) }
    private fun geometryMappable() = DisplayInputGeometry.isMappable(
        Build.VERSION.SDK_INT, captureWidth, captureHeight, displayWidth, displayHeight, defaultDisplayRequested = true,
    )
    private fun mappingFailureDetail(): String = when {
        captureWidth != displayWidth || captureHeight != displayHeight ->
            "捕获区域尺寸与默认显示不一致，无法可靠映射；输入已禁用，画面仍可观看。"
        Build.VERSION.SDK_INT < 32 ->
            "当前显示宽高比与720p视频不一致，无法可靠映射；输入已禁用，画面仍可观看。"
        else -> "系统未能确认当前显示区域，无法可靠映射；输入已禁用，画面仍可观看。"
    }
    private fun updateInputMapping() {
        if (!inputActivated || !live.get()) return
        val mappable = geometryMappable()
        val available = inputRequested && input.updateGeometry(media, generation, captureWidth, captureHeight,
            displayWidth, displayHeight, mappable)
        val detail = when {
            !mappable -> mappingFailureDetail().replace("输入已禁用", "无障碍输入已禁用")
            !available -> "请在系统设置启用无障碍服务；画面仍可观看。"
            else -> "默认显示坐标已映射，无障碍输入可用。"
        }
        val changed = inputAvailable != available || inputMappable != mappable
        inputMappable = mappable; inputAvailable = available; inputDetail = detail
        if (changed && inputRequested) callbacks.onInputMappingChanged(this, available, detail)
    }
}
