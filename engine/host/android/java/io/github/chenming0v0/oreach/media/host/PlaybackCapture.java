// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Build;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicBoolean;

/** 只使用系统播放音频捕获，绝不退回麦克风。 */
public final class PlaybackCapture implements AutoCloseable {
    private AudioRecord record;
    private final AtomicBoolean stopped = new AtomicBoolean();
    public boolean start(Context context, MediaProjection projection) {
        if (Build.VERSION.SDK_INT < 29 || context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        try {
            AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
            AudioFormat format = new AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
            int min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) return false;
            record = new AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(config)
                .setBufferSizeInBytes(Math.max(min * 2, 48000 / 5 * 4)).build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) { close(); return false; }
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) { close(); return false; }
            return true;
        } catch (RuntimeException ex) { close(); return false; }
    }
    public int read(ByteBuffer out, int frames) {
        if (stopped.get() || record == null || frames <= 0 || out.capacity() < frames * 4) return -1;
        // AudioRecord 的 direct-buffer 读取不推进 position，使用短数组精确拼接部分读取。
        short[] pcm = new short[frames * 2]; int offset = 0;
        long deadline = System.nanoTime() + 1_000_000_000L;
        while (offset < pcm.length && !stopped.get()) {
            int count = record.read(pcm, offset, pcm.length - offset, AudioRecord.READ_NON_BLOCKING);
            if (count < 0) return -1;
            if (count == 0) {
                if (System.nanoTime() > deadline) return -1;
                try { Thread.sleep(2); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); return -1; }
            } else offset += count;
        }
        if (offset != pcm.length) return -1;
        out.clear(); out.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm); return frames;
    }
    public void interrupt() { stopped.set(true); }
    @Override public void close() {
        interrupt();
        if (record != null) {
            try { if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) record.stop(); }
            finally { record.release(); record = null; }
        }
    }
}
