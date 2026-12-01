// SPDX-License-Identifier: GPL-3.0-only
// MediaCodec 平台策略依据 Moonlight Android；见 SOURCES.md。
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CodecDecoder {
    private final Surface surface;
    private final DecoderEvents events;
    private final Object lock = new Object();
    private final AtomicBoolean running = new AtomicBoolean();
    private final Map<Long, Stamp> pending = new LinkedHashMap<>();
    private MediaCodec codec;
    private HandlerThread callbacks;
    private Thread drain;
    private boolean started, waitingIdr = true, sendConfig = true, surfaceReported;
    private byte[] config = new byte[0];
    private long lastCodecPts = -1;
    private int recoveries, outputs;
    private static final long INPUT_WAIT_NANOS = 100_000_000L;
    private static final String TAG = "OreachCodec";
    private MediaCodecInfo selected;
    private List<MediaCodecInfo> candidates = new ArrayList<>();
    private int width, height, fps, colorspace;
    private boolean fastConfiguration;
    private volatile String lastError = "";
    private volatile String decoderName = "";
    private static final class Stamp {
        final long frame, pts;
        Stamp(long frame, long pts) { this.frame = frame; this.pts = pts; }
    }
    public CodecDecoder(Surface surface, DecoderEvents events) { this.surface = surface; this.events = events; }
    public String lastError() { return lastError; }
    public String decoderName() { return decoderName; }

    public int setup(int width, int height, int fps, int colorspace, String forcedCodec) {
        synchronized (lock) {
            if (codec != null) return fail("decoder 已 setup");
            if (!surface.isValid()) return fail("Surface 已失效");
            callbacks = new HandlerThread("Oreach-frame-rendered"); callbacks.start();
            candidates = CodecSelector.candidates(width, height, fps, forcedCodec);
            this.width = width; this.height = height; this.fps = fps; this.colorspace = colorspace;
            if (candidates.isEmpty()) { lastError = "没有满足请求尺寸/fps 的 H.264 decoder: " + forcedCodec; return -12; }
            selected = candidates.get(0); decoderName = selected.getName(); lastError = "";
            return 0;
        }
    }
    private String diagnostic(Exception e) {
        return e instanceof MediaCodec.CodecException ? ((MediaCodec.CodecException)e).getDiagnosticInfo() : e.toString();
    }
    private int fail(String detail) { lastError = detail; return -12; }
    public int start() {
        synchronized (lock) {
            if (started || !surface.isValid()) return fail("decoder start 状态无效");
            started = true; running.set(true);
            if (codec != null) startDrain();
            return 0;
        }
    }
    private void startDrain() {
        if (drain == null) { drain = new Thread(this::drainLoop, "Oreach-video-output"); drain.start(); }
    }
    private int configure(AvcAccessUnit au) {
        for (MediaCodecInfo candidate : candidates) {
            for (boolean fast : new boolean[]{true, false}) {
                MediaCodec trial = null;
                try {
                    trial = MediaCodec.createByCodecName(candidate.getName());
                    MediaFormat format = CodecSelector.format(candidate, width, height, fps, colorspace, fast);
                    if (au.sps != null && au.sps.length > 0) format.setByteBuffer("csd-0", ByteBuffer.wrap(au.sps));
                    if (au.pps != null && au.pps.length > 0) format.setByteBuffer("csd-1", ByteBuffer.wrap(au.pps));
                    trial.configure(format, surface, null, 0);
                    trial.setOnFrameRenderedListener((source, pts, ns) -> onRendered(source, pts, ns), new Handler(callbacks.getLooper()));
                    trial.start();
                    Log.i(TAG, "configure " + candidate.getName() + " " + width + "x" + height + " fast=" + fast
                            + " csd=" + (au.sps == null ? 0 : au.sps.length) + "/" + (au.pps == null ? 0 : au.pps.length));
                    codec = trial; selected = candidate; decoderName = candidate.getName();
                    fastConfiguration = fast; lastError = ""; startDrain();
                    return 0;
                } catch (Exception e) {
                    lastError = candidate.getName() + ": " + diagnostic(e);
                    if (trial != null) try { trial.release(); } catch (RuntimeException ignored) { }
                }
            }
        }
        return -12;
    }
    private void onRendered(MediaCodec source, long codecPts, long ns) {
        synchronized (lock) {
            if (!running.get() || source != codec || !surface.isValid()) return;
            Stamp stamp = pending.remove(codecPts);
            if (stamp != null) { recoveries = 0; events.presented(stamp.frame, stamp.pts, ns); }
        }
    }
    /** borrowed 仅在此调用内读取；不将 JNI DirectByteBuffer 存入字段或异步队列。 */
    public int submit(ByteBuffer borrowed, long frame, long pts) {
        if (!running.get()) return 0;
        synchronized (lock) {
            if (!running.get()) return 0;
            if (!surface.isValid()) { lostSurface(); return 0; }
            try {
                AvcAccessUnit au = AvcAccessUnit.copy(borrowed);
                if (au.config.length != 0 && !Arrays.equals(au.config, config)) {
                    config = au.config; sendConfig = true;
                }
                if (au.picture.length == 0) return 0;
                if (waitingIdr && !au.idr) return 1;
                if (codec == null) {
                    if (config.length == 0 || configure(au) != 0) return -12;
                }
                long codecPts = Math.max(pts, lastCodecPts + 1);
                if (pending.size() >= 120) return requestRecovery();
                if (sendConfig) {
                    if (config.length == 0) return 1;
                    // 模拟器软件解码器不消费csd-0/csd-1，参数集必须随关键帧in-band提交。
                    if (!queue(au.raw, codecPts, MediaCodec.BUFFER_FLAG_KEY_FRAME)) return requestRecovery();
                    sendConfig = false;
                } else if (!queue(au.raw, codecPts, au.idr ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0)) return requestRecovery();
                pending.put(codecPts, new Stamp(frame, pts)); lastCodecPts = codecPts; waitingIdr = false;
                return 0;
            } catch (IllegalArgumentException e) { return requestRecovery(); }
            catch (MediaCodec.CodecException e) { return recoverCodec(e); }
            catch (IllegalStateException e) { lastError = decoderName + ": " + diagnostic(e); return -12; }
        }
    }
    private boolean queue(byte[] bytes, long pts, int flags) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int index = codec.dequeueInputBuffer(0);
        long deadline = System.nanoTime() + INPUT_WAIT_NANOS;
        while (index < 0 && running.get()) {
            // 输入缓冲的归还取决于输出是否排空；drain 线程阻塞在同一把锁上，这里自行推进。
            if (System.nanoTime() >= deadline) return false;
            drainOnce(info);
            try { Thread.sleep(1); } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); return false;
            }
            index = codec.dequeueInputBuffer(0);
        }
        if (index < 0) return false;
        ByteBuffer input = codec.getInputBuffer(index);
        if (input == null || input.capacity() < bytes.length) {
            codec.queueInputBuffer(index, 0, 0, 0, 0);
            throw new IllegalArgumentException("MediaCodec input buffer 容量不足");
        }
        input.clear(); input.put(bytes); codec.queueInputBuffer(index, 0, bytes.length, pts, flags);
        return true;
    }
    private int requestRecovery() {
        if (!running.get()) return 0;
        try { codec.flush(); pending.clear(); waitingIdr = true; sendConfig = true; }
        catch (RuntimeException e) { lastError = decoderName + ": flush " + diagnostic(e); return -12; }
        events.needIdr(); return 1;
    }
    private int recoverCodec(MediaCodec.CodecException e) {
        lastError = decoderName + ": " + e.getDiagnosticInfo();
        if (++recoveries > 2) return -12;
        if (e.isTransient()) return requestRecovery();
        if (e.isRecoverable() && running.get() && surface.isValid()) {
            try {
                // recoverable 要求回到 Configured 状态，不能仅以 flush 代替重配置。
                codec.stop(); started = false;
                codec.configure(CodecSelector.format(selected, width, height, fps, colorspace, fastConfiguration), surface, null, 0);
                codec.setOnFrameRenderedListener((source, pts, ns) -> onRendered(source, pts, ns), new Handler(callbacks.getLooper()));
                if (!running.get()) return 0;
                codec.start(); started = true; pending.clear(); waitingIdr = true; sendConfig = true;
                events.needIdr(); return 1;
            } catch (RuntimeException recovery) { lastError = decoderName + ": recovery " + diagnostic(recovery); }
        }
        return -12;
    }
    private void drainOnce(MediaCodec.BufferInfo info) {
        int index = codec.dequeueOutputBuffer(info, 0);
        if (index < 0) return;
        Stamp stamp = pending.get(info.presentationTimeUs);
        boolean picture = stamp != null && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0;
        if (outputs < 3) Log.i(TAG, "output#" + outputs + " pts=" + info.presentationTimeUs
                + " flags=" + info.flags + " matched=" + (stamp != null));
        outputs++;
        if (picture) events.decoded(stamp.frame, stamp.pts);
        // 此处只完成提交；实际呈现只能由 onRendered 上报。
        codec.releaseOutputBuffer(index, picture && running.get() && surface.isValid());
    }
    private void lostSurface() {
        running.set(false);
        if (!surfaceReported) { surfaceReported = true; events.surfaceLost(); }
    }
    private void drainLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running.get()) {
            synchronized (lock) {
                if (!running.get()) break;
                if (!surface.isValid()) { lostSurface(); break; }
                try {
                    drainOnce(info);
                } catch (MediaCodec.CodecException e) {
                    if (recoverCodec(e) < 0) { running.set(false); events.failed(-12, "decode", lastError); }
                } catch (RuntimeException e) {
                    running.set(false); events.failed(-12, "decode", decoderName + ": " + diagnostic(e));
                }
            }
            try { Thread.sleep(2); } catch (InterruptedException stopped) { break; }
        }
    }
    public void stop() { running.set(false); Thread t = drain; if (t != null) t.interrupt(); }
    public void detachSurface() {
        stop();
        synchronized (lock) { /* 等待正在执行的 queue/release，旧 Surface 此后不会继续输出。 */ }
    }
    public int cleanup() {
        stop();
        try {
            if (drain != null) drain.join();
            synchronized (lock) {
                if (codec != null) {
                    try { if (started) codec.stop(); }
                    finally { codec.release(); codec = null; }
                }
                pending.clear(); config = new byte[0]; started = false;
            }
            if (callbacks != null) { callbacks.quitSafely(); callbacks.join(); callbacks = null; }
            return 0;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); return fail("decoder join 被中断，可重试 cleanup"); }
        catch (RuntimeException e) { return fail("decoder cleanup: " + diagnostic(e)); }
    }
}
