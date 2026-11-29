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
    @Volatile private var handle = 0L
    @Volatile private var media = 0L
    @Volatile private var generation = 0L
    @Volatile private var encoder: EncoderBridge? = null
    @Volatile private var audio: PlaybackCapture? = null
    private var display: VirtualDisplay? = null
    private val displayManager = service.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val metrics = DisplayMetrics().also { displayManager.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it) }
    private val rotation = displayManager.getDisplay(Display.DEFAULT_DISPLAY).rotation
    private val input = AccessibilityInputBridge({ isAuthorized() }) { detail -> HostNativeEvents.inputFailure(handle, detail) }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = revoke("capture_revoked")
        override fun onCapturedContentResize(width: Int, height: Int) {
            // 首轮只允许全屏坐标；单应用/尺寸变化须重新授权，避免误点其他应用。
            if (width != metrics.widthPixels || height != metrics.heightPixels) revoke("capture_revoked")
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
        return CapturePreparation.capabilities(service, metrics, rotation)
    }
    @Synchronized fun prepare(nativeHandle: Long, mediaId: Long, newGeneration: Long, systemAudio: Boolean, allowInput: Boolean): String {
        check(Looper.myLooper() != Looper.getMainLooper()) { "prepare 必须在媒体管理线程执行" }
        check(live.get() && !stopped.get() && consumed.compareAndSet(false, true)) { "录屏授权只能使用一次" }
        handle = nativeHandle; media = mediaId; generation = newGeneration
        check(isAuthorized()) { "录屏授权与媒体上下文不匹配" }
        val codec = EncoderBridge(handle)
        encoder = codec
        val surface = codec.configure()
        check(isAuthorized()) { "录屏授权已撤销" }
        onMain {
            check(isAuthorized())
            display = projection.createVirtualDisplay("Oreach Android Screen", EncoderBridge.WIDTH, EncoderBridge.HEIGHT,
                metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main)
            check(display != null)
        }
        if (systemAudio) {
            val capture = PlaybackCapture()
            if (!capture.start(service, projection)) throw IllegalStateException("系统播放音频捕获不可用")
            audio = capture
        }
        // API 34 的共享选择可被系统覆盖；公开 API 不能证明选择的是整个显示。
        // 12L 之前仅接受同宽高比，避免旧系统缩放策略造成坐标偏差。
        val inputMappable = Build.VERSION.SDK_INT < 34 && (Build.VERSION.SDK_INT >= 32 ||
            metrics.widthPixels.toLong() * 720 == metrics.heightPixels.toLong() * 1280)
        val inputAvailable = allowInput && inputMappable && input.activate(media, generation, metrics.widthPixels, metrics.heightPixels)
        return JSONObject().apply {
            put("compiled", true); put("available", true); put("reason", JSONObject.NULL); put("max_sessions", 1)
            put("permissions", JSONArray().put(JSONObject().put("name", "media_projection").put("state", "granted"))
                .put(JSONObject().put("name", "record_audio").put("state", if (audio != null) "granted" else "required"))
                .put(JSONObject().put("name", "accessibility").put("state", if (inputAvailable) "granted" else "required")))
            put("codecs", JSONArray().put(JSONObject().put("codec", "h264").put("max_width", 1280).put("max_height", 720)
                .put("max_fps", 30).put("bit_depths", JSONArray().put(8)).put("hdr", false)
                .put("hardware", codec.hardware()).put("implementation", codec.name())))
            put("input", input.capabilities(inputAvailable))
            put("audio", JSONObject().put("playback", false).put("system_capture", audio != null)
                .put("modes", JSONArray().put("muted").apply { if (audio != null) put("stereo") })
                .put("sample_rates", JSONArray().apply { if (audio != null) put(48000) }))
            put("displays", JSONArray().put(JSONObject().put("display_id", "android-default").put("name", "Android Screen")
                .put("x", 0).put("y", 0).put("width", metrics.widthPixels).put("height", metrics.heightPixels)
                .put("rotation_degrees", rotation * 90).put("scale_milli", (metrics.density * 1000).toInt())
                .put("virtual_display", false).put("input_mappable", inputAvailable)))
        }.toString()
    }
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
            projection.stop()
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
        val size = DisplayMetrics().also { current.getRealMetrics(it) }
        if (size.widthPixels != metrics.widthPixels || size.heightPixels != metrics.heightPixels || current.rotation != rotation) revoke("capture_revoked")
    }
}
