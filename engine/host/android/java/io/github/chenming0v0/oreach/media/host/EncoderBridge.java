// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 真实 Surface 编码器。每个实例只属于一次授权 capture。 */
public final class EncoderBridge implements AutoCloseable {
    public static final int WIDTH = 1280, HEIGHT = 720, FPS = 30;
    private final Object codecLock = new Object();
    private final ArrayBlockingQueue<Frame> frames = new ArrayBlockingQueue<>(3);
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean syncRequested = new AtomicBoolean(true);
    private volatile Throwable failure;
    private volatile long minimumIdrPts;
    private MediaCodec codec;
    private Surface surface;
    private Thread drain;
    private String name;
    private boolean hardware;
    private int maxBitrate;
    private final long handle;
    private static final class Frame {
        final byte[] bytes; final long pts; final boolean idr;
        Frame(byte[] bytes, long pts, boolean idr) { this.bytes = bytes; this.pts = pts; this.idr = idr; }
    }
    public EncoderBridge(long handle) { this.handle = handle; }
    public String name() { return name; }
    public boolean hardware() { return hardware; }
    public Surface configure() throws Exception {
        Exception last = null;
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!info.isEncoder()) continue;
            boolean avc = false;
            for (String type : info.getSupportedTypes()) avc |= "video/avc".equalsIgnoreCase(type);
            if (!avc) continue;
            MediaCodec candidate = null;
            Surface candidateSurface = null;
            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType("video/avc");
                boolean inputSurface = false;
                for (int color : caps.colorFormats) inputSurface |= color == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface;
                if (!inputSurface || !caps.getVideoCapabilities().areSizeAndRateSupported(WIDTH, HEIGHT, FPS)) continue;
                MediaFormat format = MediaFormat.createVideoFormat("video/avc", WIDTH, HEIGHT);
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                maxBitrate = caps.getVideoCapabilities().getBitrateRange().getUpper();
                format.setInteger(MediaFormat.KEY_BIT_RATE, caps.getVideoCapabilities().getBitrateRange().clamp(8_000_000));
                format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
                format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / FPS);
                format.setInteger(MediaFormat.KEY_PRIORITY, 0);
                format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
                format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
                if (Build.VERSION.SDK_INT >= 29) format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
                if (caps.getEncoderCapabilities().isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)) {
                    format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
                }
                // Baseline 无 B 帧；枚举包含该 profile 才发布能力。
                boolean baseline = false;
                for (MediaCodecInfo.CodecProfileLevel p : caps.profileLevels) baseline |= p.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline;
                if (!baseline) continue;
                format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
                candidate = MediaCodec.createByCodecName(info.getName());
                candidate.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                candidateSurface = candidate.createInputSurface();
                candidate.start();
                codec = candidate; surface = candidateSurface; name = info.getName();
                hardware = Build.VERSION.SDK_INT >= 29 && info.isHardwareAccelerated();
                running.set(true); drain = new Thread(this::drainLoop, "oreach-avc-drain"); drain.start();
                return surface;
            } catch (Exception ex) {
                last = ex;
                if (candidateSurface != null) candidateSurface.release();
                if (candidate != null) candidate.release();
            }
        }
        throw new IllegalStateException("No H264 Surface encoder passed configure/start", last);
    }
    public void requestSyncFrame() {
        minimumIdrPts = System.nanoTime() / 1000;
        frames.clear(); syncRequested.set(true);
    }
    public void setBitrate(int bitrate) {
        synchronized (codecLock) {
            if (!running.get()) return;
            Bundle values = new Bundle(); values.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, Math.min(maxBitrate, bitrate));
            codec.setParameters(values);
        }
    }
    private static byte[] copy(ByteBuffer source) {
        ByteBuffer value = source.duplicate(); byte[] bytes = new byte[value.remaining()]; value.get(bytes); return bytes;
    }
    private void drainLoop() {
        AvcAccessUnits avc = new AvcAccessUnits();
        ByteArrayOutputStream partial = new ByteArrayOutputStream(); long partialPts = -1;
        boolean waitingIdr = true; long lastPts = -1;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (running.get()) {
                byte[] bytes = null; int flags = 0; long pts = 0;
                synchronized (codecLock) {
                    if (syncRequested.getAndSet(false)) {
                        Bundle request = new Bundle(); request.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                        codec.setParameters(request); waitingIdr = true;
                    }
                    int index = codec.dequeueOutputBuffer(info, 10_000);
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat format = codec.getOutputFormat();
                        avc = new AvcAccessUnits();
                        for (String key : new String[]{"csd-0", "csd-1"}) if (format.containsKey(key)) avc.configuration(copy(format.getByteBuffer(key)));
                        waitingIdr = true; syncRequested.set(true);
                    } else if (index >= 0) {
                        try {
                            if (info.size > 0) {
                                ByteBuffer data = codec.getOutputBuffer(index).duplicate();
                                data.position(info.offset); data.limit(info.offset + info.size);
                                bytes = copy(data); flags = info.flags; pts = info.presentationTimeUs;
                            }
                        } finally { codec.releaseOutputBuffer(index, false); }
                    }
                }
                if (bytes == null) continue;
                if ((flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                if (partial.size() != 0 || (flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) {
                    if (partialPts == -1) partialPts = pts;
                    if (partialPts != pts || partial.size() + bytes.length > 4 * 1024 * 1024) throw new IllegalStateException("Invalid partial access unit");
                    partial.write(bytes, 0, bytes.length);
                    if ((flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) continue;
                    bytes = partial.toByteArray(); partial.reset(); partialPts = -1;
                }
                AvcAccessUnits.Unit unit = avc.normalize(bytes, (flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0);
                if (unit == null) continue;
                if (pts <= lastPts) throw new IllegalStateException("Non-monotonic encoder PTS");
                lastPts = pts;
                if (waitingIdr && (!unit.idr || pts < minimumIdrPts)) continue;
                if (unit.idr) waitingIdr = false;
                if (!frames.offer(new Frame(unit.bytes, pts, unit.idr))) {
                    frames.clear(); waitingIdr = true; syncRequested.set(true);
                }
            }
        } catch (Throwable ex) {
            if (running.get()) {
                failure = ex; HostNativeEvents.captureFailure(handle, "MediaCodec drain failed");
                HostNativeEvents.stop(handle, "failed");
            }
        } finally { running.set(false); }
    }
    public int read(ByteBuffer destination, long[] metadata) throws InterruptedException {
        if (failure != null) return -1;
        Frame frame = frames.poll(20, TimeUnit.MILLISECONDS);
        if (frame == null) return running.get() ? 0 : -1;
        if (frame.pts < minimumIdrPts) return 0;
        if (destination.capacity() < frame.bytes.length || metadata.length < 2) return -1;
        destination.clear(); destination.put(frame.bytes);
        metadata[0] = frame.pts; metadata[1] = frame.idr ? 1 : 0;
        return frame.bytes.length;
    }
    public void interrupt() { running.set(false); }
    public void joinDrain() throws InterruptedException {
        interrupt();
        if (drain != null && drain != Thread.currentThread()) { drain.join(); drain = null; }
        frames.clear();
    }
    public void releaseCodec() {
        synchronized (codecLock) {
            if (surface != null) { surface.release(); surface = null; }
            if (codec != null) { try { codec.stop(); } finally { codec.release(); codec = null; } }
        }
    }
    @Override public void close() throws InterruptedException { joinDrain(); releaseCodec(); }
}
