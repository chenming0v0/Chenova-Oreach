// SPDX-License-Identifier: GPL-3.0-only
// AudioTrack 配置参考 Moonlight Android AndroidAudioRenderer；见 SOURCES.md。
package io.github.chenming0v0.oreach.media.client;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AudioOutput {
    private final DecoderEvents events;
    private final Object lock = new Object();
    private final ArrayDeque<short[]> queue = new ArrayDeque<>();
    private final AtomicBoolean running = new AtomicBoolean();
    private AudioTrack track;
    private Thread worker;
    private int channels, rate, queuedSamples;
    private long writtenSamples, wraps, previousHead, reported;
    private volatile String lastError = "";
    private int volumePercent = 100;
    private VolumeListener volumeListener;
    interface VolumeListener {
        void changed();
        void released();
    }
    synchronized void observeVolume(VolumeListener listener) { volumeListener = listener; }
    private void volumeChanged() { if (volumeListener != null) volumeListener.changed(); }
    public synchronized int volumePercent() {
        return track != null && running.get() && track.getState() == AudioTrack.STATE_INITIALIZED ? volumePercent : -1;
    }
    public synchronized int setVolume(int percent) {
        if (percent < 0 || percent > 100) throw new IllegalArgumentException("音量必须在 0..100 之间");
        if (track == null || !running.get()) throw new IllegalStateException("unsupported: 当前音频未播放");
        int result = track.setVolume(percent / 100f);
        if (result != AudioTrack.SUCCESS) throw new IllegalStateException("audio_unavailable: AudioTrack.setVolume=" + result);
        volumePercent = percent;
        volumeChanged();
        return volumePercent;
    }
    public AudioOutput(DecoderEvents events) { this.events = events; }
    public String lastError() { return lastError; }

    // common-c 使用 Windows speaker mask，Android 的标准输出位移为 2。
    static int androidMask(int count, int mask) {
        if (count < 1 || count > 8 || Integer.bitCount(mask) != count || (mask & ~0x63f) != 0)
            throw new IllegalArgumentException("不支持的 speaker channel mask");
        if (count == 1 && mask == 4) return AudioFormat.CHANNEL_OUT_MONO;
        int result = (mask & 0x3f) << 2;
        if ((mask & 0x200) != 0) result |= AudioFormat.CHANNEL_OUT_SIDE_LEFT;
        if ((mask & 0x400) != 0) result |= AudioFormat.CHANNEL_OUT_SIDE_RIGHT;
        return result;
    }
    private static AudioTrack create(int sampleRate, int channelMask, int samplesPerFrame, boolean fast) {
        int count = Integer.bitCount(channelMask);
        int minimum = AudioTrack.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IllegalArgumentException("AudioTrack 不支持采样率或声道");
        int frameBytes = samplesPerFrame * count * 2;
        int bytes = ((Math.max(minimum, frameBytes * 2) + frameBytes - 1) / frameBytes) * frameBytes;
        AudioTrack.Builder builder = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(channelMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(bytes);
        if (Build.VERSION.SDK_INT >= 26 && fast && AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) == sampleRate)
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
        AudioTrack result = builder.build();
        if (result.getState() != AudioTrack.STATE_INITIALIZED) { result.release(); throw new IllegalStateException("AudioTrack 未初始化"); }
        return result;
    }
    public static JSONObject capabilities() throws Exception {
        JSONArray modes = new JSONArray().put("muted");
        for (int count : new int[]{2, 6, 8}) {
            AudioTrack probe = null;
            try {
                int mask = count == 2 ? 3 : count == 6 ? 0x3f : 0x63f;
                probe = create(48000, androidMask(count, mask), 240, false);
                modes.put(count == 2 ? "stereo" : count == 6 ? "surround51" : "surround71");
            } catch (RuntimeException unavailable) { /* 该输出配置不发布为可用。 */ }
            finally { if (probe != null) probe.release(); }
        }
        boolean available = modes.length() > 1;
        return new JSONObject().put("playback", available).put("system_capture", false)
                .put("modes", modes).put("sample_rates", available ? new JSONArray().put(48000) : new JSONArray());
    }
    public synchronized int setup(int sampleRate, int channelCount, int channelMask, int samplesPerFrame) {
        if (track != null) { lastError = "AudioTrack 已 setup"; return -13; }
        channels = channelCount; rate = sampleRate;
        for (boolean fast : new boolean[]{true, false}) try {
            AudioTrack created = create(rate, androidMask(channels, channelMask), samplesPerFrame, fast);
            try {
                int result = created.setVolume(1f);
                if (result != AudioTrack.SUCCESS) throw new IllegalStateException("AudioTrack.setVolume=" + result);
            } catch (RuntimeException failure) { created.release(); throw failure; }
            track = created; volumePercent = 100; return 0;
        } catch (RuntimeException e) { lastError = e.toString(); }
        return -13;
    }
    public synchronized int start() {
        if (track == null || running.get()) { lastError = "AudioTrack start 状态无效"; return -13; }
        try {
            track.play(); running.set(true); worker = new Thread(this::writeLoop, "Oreach-audio-output"); worker.start();
            volumeChanged(); return 0;
        } catch (RuntimeException e) { running.set(false); volumeChanged(); lastError = e.toString(); return -13; }
    }
    /** 同步复制 native PCM；有界队列只持有 Java 自有数组。 */
    public int submit(ByteBuffer borrowed, int frames) {
        if (!running.get()) return 0;
        short[] pcm = new short[frames * channels];
        borrowed.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer().get(pcm);
        synchronized (lock) {
            if (!running.get()) return 0;
            // 保留当前正在播放的数据，丢弃尚未播放的旧 PCM 以限制积压。
            while (!queue.isEmpty() && queuedSamples + pcm.length > rate * channels * 40 / 1000)
                queuedSamples -= queue.removeFirst().length;
            queue.addLast(pcm); queuedSamples += pcm.length; lock.notifyAll(); return 0;
        }
    }
    private void playbackProgress() {
        long head = Integer.toUnsignedLong(track.getPlaybackHeadPosition());
        if (head < previousHead) wraps += 1L << 32;
        previousHead = head;
        long played = Math.min(writtenSamples, wraps + head);
        if (played > reported) { reported = played; events.played(played, System.nanoTime()); }
    }
    private void writeLoop() {
        try {
            while (running.get()) {
                short[] pcm;
                synchronized (lock) {
                    pcm = queue.pollFirst();
                    if (pcm != null) queuedSamples -= pcm.length;
                }
                if (pcm != null) {
                    int offset = 0;
                    while (running.get() && offset < pcm.length) {
                        int written = track.write(pcm, offset, pcm.length - offset, AudioTrack.WRITE_NON_BLOCKING);
                        if (written < 0) throw new IllegalStateException("AudioTrack.write=" + written);
                        offset += written; writtenSamples += written; playbackProgress();
                        if (written == 0) Thread.sleep(2);
                    }
                }
                playbackProgress();
                synchronized (lock) { if (running.get() && queue.isEmpty()) lock.wait(5); }
            }
        } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
        catch (RuntimeException e) {
            lastError = e.toString();
            synchronized (this) { running.set(false); volumeChanged(); }
            events.failed(-13, "audio", lastError);
        }
    }
    public synchronized void stop() {
        running.set(false); volumeChanged();
        synchronized (lock) { lock.notifyAll(); }
        if (worker != null) worker.interrupt();
    }
    public int cleanup() {
        stop();
        try {
            if (worker != null) worker.join();
            synchronized (this) {
                try {
                    if (track != null) {
                        try { track.pause(); track.flush(); }
                        finally { try { track.release(); } finally { track = null; } }
                    }
                } finally {
                    volumePercent = 100;
                    VolumeListener listener = volumeListener; volumeListener = null;
                    if (listener != null) listener.released();
                }
            }
            synchronized (lock) { queue.clear(); queuedSamples = 0; }
            return 0;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); lastError = "AudioTrack join 被中断，可重试 cleanup"; return -13; }
        catch (RuntimeException e) { lastError = e.toString(); return -13; }
    }
}
