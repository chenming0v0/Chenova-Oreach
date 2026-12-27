// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/** 捕获 REMOTE_SUBMIX 系统输出；不切换到麦克风。Android 11 以下保持静音。 */
internal class PrivilegedAudio(private val context: Context) : AutoCloseable {
    private val stopped = AtomicBoolean()
    private val gate = Any()
    private var record: AudioRecord? = null

    // 仅在 shell/root 用户服务中调用隐藏的 REMOTE_SUBMIX(8) 音源；权限异常由下方捕获并静音。
    @SuppressLint("MissingPermission", "WrongConstant")
    fun start(): Boolean = synchronized(gate) {
        if (stopped.get() || Build.VERSION.SDK_INT < 31) return false
        if (record != null) return true
        try {
            val min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            check(min > 0)
            val builder = AudioRecord.Builder().setAudioSource(8)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).setBufferSizeInBytes(maxOf(min * 4, 19200))
            // Binder 身份仍为进程的 shell/root；使用该进程的 shell 音频归属，而非普通应用 UID。
            val shellContext = object : ContextWrapper(context) {
                override fun getPackageName() = "com.android.shell"
                override fun getOpPackageName() = "com.android.shell"
                override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(2000)
                    .setPackageName("com.android.shell").build()
            }
            AudioRecord.Builder::class.java.getMethod("setContext", Context::class.java).invoke(builder, shellContext)
            record = builder.build()
            check(record?.state == AudioRecord.STATE_INITIALIZED)
            record!!.startRecording()
            check(record?.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            true
        } catch (_: Exception) { record?.release(); record = null; false }
    }

    fun read(frames: Int): ByteArray = synchronized(gate) {
        if (stopped.get() || frames !in 1..16384) return ByteArray(0)
        val current = record ?: return ByteArray(0)
        val bytes = ByteArray(frames * 4)
        var offset = 0
        val deadline = SystemClock.uptimeMillis() + 1000
        try {
            while (offset < bytes.size && !stopped.get()) {
                val count = current.read(bytes, offset, bytes.size - offset, AudioRecord.READ_NON_BLOCKING)
                if (count < 0 || SystemClock.uptimeMillis() > deadline) return ByteArray(0)
                if (count == 0) Thread.sleep(2) else offset += count
            }
        } catch (_: Exception) { return ByteArray(0) }
        if (offset == bytes.size) bytes else ByteArray(0)
    }

    override fun close() {
        stopped.set(true)
        synchronized(gate) { record?.release(); record = null }
    }
}
