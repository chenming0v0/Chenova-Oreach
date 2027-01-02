// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.view.Surface;
import java.nio.ByteBuffer;
import org.json.JSONObject;

/** 应用在调用 Rust sink factory 前从应用 ClassLoader 初始化此类。 */
public final class NativeBridge implements DecoderEvents {
    static { System.loadLibrary("oreach_android_media"); }
    private final long owner;
    private final Surface surface;
    private volatile VideoFrameFeed.Stream frameFeed;
    private final MoonlightDecoder video;
    private final AudioOutput audio;
    /** Surface批准生命周期由平台持有，旧sink回收后才允许再次认领音频。 */
    public interface StreamAudioBinding {
        void reattach();
        int volume();
        void rememberVolume(int percent);
    }
    private static final java.util.IdentityHashMap<Surface, StreamAudioBinding> streamAudio = new java.util.IdentityHashMap<>();
    private final StreamAudioBinding audioBinding;
    public static void bindStreamAudio(Surface surface, StreamAudioBinding binding) {
        synchronized (streamAudio) {
            if (streamAudio.containsKey(surface)) throw new IllegalStateException("Surface音频批准已登记");
            streamAudio.put(surface, binding);
        }
    }
    public static void unbindStreamAudio(Surface surface) {
        synchronized (streamAudio) { streamAudio.remove(surface); }
    }
    private volatile StreamOutputObservation observation;
    private String forcedImplementation = "";
    private boolean muted;
    private long received, decoded, presented, audioPackets, audioDecoded, audioPlayed, lastPts, lastTime, drops;
    private long lastStatisticsNs;
    private final Object statisticsLock = new Object();
    public NativeBridge(long owner, Surface surface) {
        this.surface = surface;
        this.owner = owner; video = new MoonlightDecoder(surface, this); audio = new AudioOutput(this);
        synchronized (streamAudio) { audioBinding = streamAudio.get(surface); }
        if (audioBinding != null) audioBinding.reattach();
        SessionAudioOutput.attach(surface, audio);
    }
    public static void initialize() { /* 类初始化完成后 JNI 缓存已登记。 */ }
    public static String capabilities() throws Exception { return MoonlightCapabilities.capabilities(); }
    public static String capabilities(int width, int height) throws Exception { return MoonlightCapabilities.capabilities(width, height); }
    public static String modeEvidence(String codec, int width, int height, int fps) throws Exception {
        return MoonlightCapabilities.modeEvidence(codec, width, height, fps);
    }
    public static native void detachSurface(Surface surface);
    private static native void nativeEvent(long owner, int kind, int status, long frame, long pts, long timeUs, long value, String payload);
    public void options(String forcedCodec, boolean isMuted) { forcedImplementation = forcedCodec == null ? "" : forcedCodec; muted = isMuted; }
    public int videoCapabilities(int w, int h, int fps, String codec) { return video.capabilities(w, h, fps, codec, forcedImplementation); }
    public int videoSetup(int w, int h, int fps, int color, String codec) {
        int result = videoResult(video.setup(w, h, fps, color, codec, forcedImplementation));
        if (result == 0) frameFeed = VideoFrameFeed.begin(surface, w, h, fps);
        return result;
    }
    public int videoStart() { return videoResult(video.start()); }
    public int videoSubmit(ByteBuffer data, long frame, long pts, boolean keyFrame) {
        synchronized (statisticsLock) { received++; }
        int rc = video.submit(data, frame, pts, keyFrame);
        synchronized (statisticsLock) { if (rc == 1) drops++; }
        statistics();
        return videoResult(rc);
    }
    private void stopFrameFeed() {
        VideoFrameFeed.Stream stream = frameFeed;
        if (stream != null) stream.stop();
    }
    public void videoStop() { video.stop(); stopFrameFeed(); }
    public void videoDetach() { video.detachSurface(); stopFrameFeed(); }
    public int videoCleanup() { stopFrameFeed(); return video.cleanup(); }
    public int audioSetup(int rate, int channels, int mask, int samples) { return audioResult(audio.setup(rate, channels, mask, samples)); }
    public int audioStart() {
        int result = audio.start();
        if (result == 0 && audioBinding != null) audio.setVolume(audioBinding.volume());
        return audioResult(result);
    }
    public int audioSubmit(ByteBuffer data, int frames) {
        synchronized (statisticsLock) { audioPackets++; audioDecoded += frames; }
        return audioResult(audio.submit(data, frames));
    }
    private int videoResult(int rc) { if (rc < 0) failed(rc, "decode", video.lastError()); return rc; }
    private int audioResult(int rc) { if (rc < 0) failed(rc, "audio", audio.lastError()); return rc; }
    public void audioStop() {
        int percent = audio.volumePercent();
        if (percent >= 0 && audioBinding != null) audioBinding.rememberVolume(percent);
        audio.stop();
    }
    public int audioCleanup() { audioStop(); return audio.cleanup(); }
    public String lastError(boolean isAudio) { return isAudio ? audio.lastError() : video.lastError(); }
    public String decoderName() { return video.decoderName(); }
    @Override public void observing(StreamOutputObservation observation) { this.observation = observation; }
    public String streamObservation(long mediaId, long wireMediaId, long generation) {
        StreamOutputObservation current = observation;
        StreamOutputObservation.Snapshot snapshot = current == null
                ? StreamOutputObservation.Snapshot.pending(1) : current.snapshot();
        return snapshot.json(owner, mediaId, wireMediaId, generation);
    }
    private void emit(int kind, int status, long frame, long pts, long timeUs, long value, String payload) {
        nativeEvent(owner, kind, status, frame, pts, timeUs, value, payload);
    }
    @Override public void decoded(long frame, long pts) {
        synchronized (statisticsLock) { decoded++; }
        emit(5, 0, frame, pts, 0, 0, null);
    }
    @Override public void presented(long frame, long pts, long ns) {
        synchronized (statisticsLock) { presented++; lastPts = pts; lastTime = ns / 1000; }
        emit(6, 0, frame, pts, ns / 1000, 0, null); statistics();
    }
    @Override public void played(long frames, long ns) {
        synchronized (statisticsLock) { audioPlayed = frames; }
        emit(7, 0, 0, 0, ns / 1000, frames, null); statistics();
    }
    private void statistics() {
        synchronized (statisticsLock) {
            long now = System.nanoTime();
            if (lastStatisticsNs != 0 && now - lastStatisticsNs < 1_000_000_000L) return;
            lastStatisticsNs = now;
            try {
                JSONObject s = new JSONObject().put("frames_received", received).put("frames_decoded", Math.max(decoded, video.decodedCount()))
                        .put("frames_presented", presented).put("last_presented_pts_us", presented == 0 ? JSONObject.NULL : lastPts)
                        .put("last_presented_monotonic_us", presented == 0 ? JSONObject.NULL : lastTime)
                        .put("audio_packets_received", audioPackets).put("audio_frames_decoded", audioDecoded)
                        .put("audio_frames_played", audioPlayed).put("audio_frames_captured", 0)
                        .put("video_packets_dropped", drops).put("oversize_datagrams", 0).put("video_queue_age_us", 0)
                        .put("decoder_name", video.decoderName().isEmpty() ? JSONObject.NULL : video.decoderName())
                        .put("encoder_name", JSONObject.NULL).put("audio_source", muted ? "none" : "remote_opus");
                emit(8, 0, 0, 0, 0, 0, s.toString());
            } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }
    }
    @Override public void needIdr() { emit(11, 0, 0, 0, 0, 0, null); }
    @Override public void surfaceLost() { emit(10, 0, 0, 0, 0, 0, "\"surface_lost\""); }
    @Override public void failed(int status, String stage, String detail) {
        try {
            String bounded = detail.length() > 400 ? detail.substring(0, 400) : detail;
            JSONObject error = new JSONObject().put("code", status == -13 ? "audio_unavailable" : "decoder_unavailable")
                    .put("stage", stage).put("detail", bounded).put("retryable", false).put("upstream_code", JSONObject.NULL);
            emit(9, status, 0, 0, 0, 0, new JSONObject().put("schema_version", 1).put("error", error).toString());
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }
}
