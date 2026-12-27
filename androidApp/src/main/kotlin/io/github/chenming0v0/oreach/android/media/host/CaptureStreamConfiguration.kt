// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import io.github.chenming0v0.oreach.domain.StreamResolution
import android.os.Looper
import android.view.Surface
import io.github.chenming0v0.oreach.media.host.EncoderBridge
import io.github.chenming0v0.oreach.media.host.EncoderSelection
import org.json.JSONObject
import java.nio.ByteBuffer

/** 仅管理同一 capture 内的编码实例；系统 Projection/VD/音频由 HostCaptureBridge 持有。 */
internal class CaptureStreamConfiguration(
    private val authorized: () -> Boolean,
    private val pauseInput: () -> Unit,
    private val detach: () -> Unit,
    private val attach: (Surface, Int, Int) -> Unit,
    private val publishGeometry: () -> Unit,
    private val revoke: () -> Unit,
    private val observeStage: (String) -> Unit = {},
) {
    data class Installed(val revision: Long, val width: Int, val height: Int, val fps: Int,
        val encoderBitrateKbps: Int, val encoder: EncoderBridge)
    @Volatile var installed: Installed? = null
        private set
    @Volatile private var pending: EncoderBridge? = null
    @Volatile var reconfiguring = false
        private set
    @Volatile var accepted = false
        private set
    private var handle = 0L
    private data class Permit(val id: String, val revision: Long)
    private var prepared: Permit? = null
    private val consumedPermits = mutableSetOf<String>()

    /** 仅由已经完成旧原生session join的私有入口登记。 */
    @Synchronized fun armReconfigure(permitId: String, fromConfigRevision: Long): Boolean {
        background(); checkAuthorized()
        val current = installed ?: return false
        if (!accepted || reconfiguring || current.revision != fromConfigRevision ||
            permitId.length != 32 || permitId.any { it !in '0'..'9' && it !in 'a'..'f' } ||
            permitId in consumedPermits) return false
        val permit = Permit(permitId, fromConfigRevision)
        if (prepared != null) return prepared == permit
        prepared = permit
        return true
    }

    @Synchronized fun configurePrepared(permitId: String, width: Int, height: Int, fps: Int,
        encoderBitrateKbps: Int, sourceRefreshRate: Float): String {
        background(); checkAuthorized()
        val permit = requireNotNull(prepared) { "缺少已回收旧流的重配许可" }
        check(permit.id == permitId && installed?.revision == permit.revision && accepted)
        prepared = null
        check(consumedPermits.add(permitId)) { "重配许可已消费" }
        return configureInstalled(width, height, fps, encoderBitrateKbps, sourceRefreshRate)
    }

    private fun checkAuthorized() = check(authorized()) { "capture_revoked: 录屏会话已停止" }
    private fun background() = check(Looper.myLooper() != Looper.getMainLooper()) { "编码配置必须在媒体管理线程执行" }

    @Synchronized fun bootstrap(nativeHandle: Long, size: StreamResolution = StreamResolution.compatibility): Installed {
        background(); checkAuthorized(); check(installed == null)
        handle = nativeHandle
        val codec = EncoderBridge(handle)
        pending = codec
        var actual = size
        try {
            codec.configure(size.width, size.height, EncoderSelection.DEFAULT_FPS, EncoderSelection.DEFAULT_BITRATE_KBPS, null)
        } catch (failure: IllegalStateException) {
            if (size == StreamResolution.compatibility) throw failure
            checkAuthorized()
            actual = StreamResolution.compatibility
            codec.configure(actual.width, actual.height, EncoderSelection.DEFAULT_FPS, EncoderSelection.DEFAULT_BITRATE_KBPS, null)
        }
        checkAuthorized()
        return Installed(1, actual.width, actual.height,
            EncoderSelection.DEFAULT_FPS, EncoderSelection.DEFAULT_BITRATE_KBPS, codec).also { installed = it; pending = null }
    }

    @Synchronized fun configure(width: Int, height: Int, fps: Int, encoderBitrateKbps: Int, sourceRefreshRate: Float): String {
        background(); checkAuthorized(); check(!accepted) { "本次录屏已应用初始画面配置" }
        return configureInstalled(width, height, fps, encoderBitrateKbps, sourceRefreshRate)
    }

    private fun configureInstalled(width: Int, height: Int, fps: Int, encoderBitrateKbps: Int, sourceRefreshRate: Float): String {
        val old = requireNotNull(installed) { "capture_unavailable: 默认编码器尚未准备" }
        val reason = EncoderSelection.modeReason(old.encoder.codecInfo(), width, height, fps, sourceRefreshRate)
        check(reason == null) { reason.orEmpty() }
        val bps = EncoderSelection.bitrateBps(encoderBitrateKbps)
        check(EncoderSelection.supports(old.encoder.codecInfo(), width, height, fps, bps)) { "编码器不支持协商后的目标码率" }
        reconfiguring = true
        try {
            pauseInput(); observeStage("input_paused"); checkAuthorized()
            val codec = if (old.width == width && old.height == height && old.fps == fps) {
                old.encoder.setBitrate(bps)
                old.encoder
            } else {
                detach(); observeStage("detached"); checkAuthorized()
                old.encoder.joinDrain()
                old.encoder.releaseCodec()
                installed = null
                checkAuthorized()
                val next = EncoderBridge(handle)
                pending = next
                // offer 与实际配置绑定同一 implementation；失败不会换成未声明的 codec。
                observeStage("before_codec")
                checkAuthorized()
                next.configure(width, height, fps, encoderBitrateKbps, old.encoder.name())
                observeStage("codec_started")
                checkAuthorized()
                observeStage("before_attach")
                checkAuthorized()
                attach(requireNotNull(next.inputSurface()), width, height)
                observeStage("attached")
                checkAuthorized()
                next
            }
            checkAuthorized()
            installed = Installed(old.revision + 1, width, height, fps, encoderBitrateKbps, codec)
            pending = null
            codec.requestSyncFrame()
            checkAuthorized()
            accepted = true
            reconfiguring = false
            publishGeometry()
            checkAuthorized()
            return observation().toString()
        } catch (failure: Exception) {
            // interrupt 只发撤销信号；资源回收继续由原管理线程的统一 stop/join 完成。
            revoke()
            throw failure
        } finally { reconfiguring = false }
    }

    fun observation(): JSONObject {
        val current = installed ?: return JSONObject().put("configured", false)
        val value = current.encoder.observation().put("config_revision", current.revision).put("stream_accepted", accepted)
        // 观察不能将重配中的新接受值贴到旧revision，也不能阻塞主线程等待配置锁。
        if (installed !== current || reconfiguring || !authorized()) value.put("configured", false)
        return value
    }
    fun read(destination: ByteBuffer, metadata: LongArray): Int {
        val current = installed ?: return -1
        if (!accepted || reconfiguring || !authorized() || metadata.size < 3) return -1
        val count = current.encoder.read(destination, metadata)
        // 只改码率会更新目标值，但同一编码器仍在输出同一代次的帧。
        if (installed?.revision != current.revision || reconfiguring || !authorized()) return -1
        metadata[2] = current.revision
        return count
    }
    fun requestSyncFrame() { checkAuthorized(); requireNotNull(installed).encoder.requestSyncFrame() }
    @Synchronized fun setBitrate(bps: Int) {
        checkAuthorized()
        require(bps % 1000 == 0) { "编码目标码率必须为整数 kbps" }
        val current = requireNotNull(installed)
        current.encoder.setBitrate(bps)
        installed = current.copy(encoderBitrateKbps = bps / 1000)
    }
    fun interrupt() { installed?.encoder?.interrupt(); pending?.interrupt() }
    @Synchronized fun joinDrain() {
        installed?.encoder?.joinDrain()
        pending?.joinDrain()
    }
    @Synchronized fun releaseCodecs() {
        installed?.encoder?.releaseCodec(); installed = null
        pending?.releaseCodec(); pending = null
    }
}
