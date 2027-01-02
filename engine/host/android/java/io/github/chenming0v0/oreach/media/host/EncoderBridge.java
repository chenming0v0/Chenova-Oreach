// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** 真实 Surface 编码器。每个实例只属于一次授权 capture。 */
public final class EncoderBridge implements AutoCloseable {
    private static final AtomicLong instances = new AtomicLong();
    private final long instance = instances.incrementAndGet();
    private final AtomicLong syncRevision = new AtomicLong();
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
    private String videoCodec = "h264";
    private boolean hardware;
    private MediaCodecInfo selected;
    private int width, height, fps;
    private volatile int bitrateBps;
    private volatile long firstIdrPts = -1, firstIdrAtNanos;
    private volatile MediaFormat outputFormat;
    private String actualOutputMime;
    private MediaFormat observedFormat;
    private Object previousOutputFps, previousOutputBitrate;
    private boolean parametersChanged, freshFps, freshBitrate;
    private final long handle;
    private static final class Frame {
        final byte[] bytes; final long pts, revision; final boolean idr;
        Frame(byte[] bytes, long pts, boolean idr, long revision) { this.bytes = bytes; this.pts = pts; this.idr = idr; this.revision = revision; }
    }
    public EncoderBridge(long handle) { this.handle = handle; }
    public String name() { return name; }
    public String codec() { return videoCodec; }
    public boolean hardware() { return hardware; }
    public MediaCodecInfo codecInfo() { return selected; }
    public Surface inputSurface() { return surface; }
    public long instanceId() { return instance; }
    public Surface configure(int width, int height, int fps, int encoderBitrateKbps, String requiredName) throws Exception {
        return configure(width, height, fps, encoderBitrateKbps, requiredName, "h264");
    }
    public Surface configure(int width, int height, int fps, int encoderBitrateKbps, String requiredName, String videoCodec) throws Exception {
        EncoderSelection.mime(videoCodec);
        if (codec != null || drain != null) throw new IllegalStateException("编码器实例只能配置一次");
        int bps = EncoderSelection.bitrateBps(encoderBitrateKbps);
        Exception last = null;
        for (MediaCodecInfo info : EncoderSelection.candidates(videoCodec, width, height, fps, bps, requiredName)) {
            MediaCodec candidate = null;
            Surface candidateSurface = null;
            try {
                MediaFormat format = format(info, videoCodec, width, height, fps, bps);
                candidate = MediaCodec.createByCodecName(info.getName());
                candidate.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                candidateSurface = candidate.createInputSurface();
                candidate.start();
                MediaCodecInfo actual = candidate.getCodecInfo();
                if (!EncoderSelection.supports(actual, videoCodec, width, height, fps, bps)) throw new IllegalStateException("实际编码器不支持请求模式");
                codec = candidate; surface = candidateSurface; selected = actual; name = actual.getName();
                hardware = EncoderSelection.hardware(actual);
                this.width = width; this.height = height; this.fps = fps; bitrateBps = bps;
                this.videoCodec = videoCodec;
                running.set(true); drain = new Thread(this::drainLoop, "oreach-" + videoCodec + "-drain"); drain.start();
                return surface;
            } catch (Exception ex) {
                last = ex;
                if (candidateSurface != null) candidateSurface.release();
                if (candidate != null) candidate.release();
            }
        }
        throw new IllegalStateException("没有 " + videoCodec + " Surface 编码器接受请求的尺寸、帧率与码率", last);
    }
    static MediaFormat format(MediaCodecInfo info, int width, int height, int fps, int bps) {
        return format(info, "h264", width, height, fps, bps);
    }
    static MediaFormat format(MediaCodecInfo info, String videoCodec, int width, int height, int fps, int bps) {
        String mime = EncoderSelection.mime(videoCodec);
        MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bps);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        if (Build.VERSION.SDK_INT >= 29) {
            format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, (float) fps);
            format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        }
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        // 静态画面重复上一帧用于保活；该行为不是源内容更新证据。
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps);
        format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
        format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        format.setInteger(MediaFormat.KEY_PROFILE, EncoderSelection.profile(videoCodec));
        if (info.getCapabilitiesForType(mime).getEncoderCapabilities()
                .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))
            format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        return format;
    }
    public void requestSyncFrame() {
        synchronized (codecLock) {
            if (!running.get()) throw new IllegalStateException("编码器已停止");
            // Do not compare MediaCodec buffer PTS against System.nanoTime():
            // Surface encoders may use a different clock base (e.g. 0-based or boottime).
            minimumIdrPts = 0;
            syncRevision.incrementAndGet(); frames.clear(); syncRequested.set(true);
        }
    }
    public void setBitrate(int bps) {
        synchronized (codecLock) {
            if (!running.get() || failure != null) throw new IllegalStateException("编码器不可用", failure);
            if (bps <= 0 || bps > EncoderSelection.MAX_BITRATE_BPS || !EncoderSelection.supports(selected, videoCodec, width, height, fps, bps))
                throw new IllegalArgumentException("编码目标码率超出实际编码器范围");
            Bundle values = new Bundle(); values.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps);
            codec.setParameters(values);
            // setParameters接受值不能使旧outputFormat成为新配置的实际证据。
            previousOutputFps = observedNumber(outputFormat, MediaFormat.KEY_FRAME_RATE);
            previousOutputBitrate = observedNumber(outputFormat, MediaFormat.KEY_BIT_RATE);
            parametersChanged = true;
            firstIdrPts = -1; firstIdrAtNanos = 0;
            observedFormat = null; freshFps = false; freshBitrate = false;
            bitrateBps = bps;
        }
    }
    public JSONObject observation() throws Exception {
        JSONObject value = new JSONObject().put("encoder_instance", instance).put("encoder_name", name).put("codec", videoCodec)
                .put("hardware", hardware).put("width", width).put("height", height).put("fps", fps)
                .put("encoder_bitrate_kbps", bitrateBps / 1000).put("configured", codec != null && running.get() && failure == null)
                .put("max_fps_to_encoder", Build.VERSION.SDK_INT >= 29 ? (float) fps : JSONObject.NULL)
                .put("repeat_previous_frame_after_us", 1_000_000L / fps)
                .put("first_idr_pts_us", firstIdrPts >= 0 ? firstIdrPts : JSONObject.NULL)
                .put("first_idr_monotonic_ns", firstIdrAtNanos > 0 ? firstIdrAtNanos : JSONObject.NULL);
        synchronized (codecLock) {
            value.put("output_mime", actualOutputMime == null ? JSONObject.NULL : actualOutputMime);
            value.put("output_width", observedNumber(observedFormat, MediaFormat.KEY_WIDTH));
            value.put("output_height", observedNumber(observedFormat, MediaFormat.KEY_HEIGHT));
            value.put("output_frame-rate", freshFps ? observedNumber(observedFormat, MediaFormat.KEY_FRAME_RATE) : JSONObject.NULL);
            value.put("output_bitrate", freshBitrate ? observedNumber(observedFormat, MediaFormat.KEY_BIT_RATE) : JSONObject.NULL);
        }
        return value;
    }
    private static Object observedNumber(MediaFormat format, String key) {
        if (format == null || !format.containsKey(key)) return JSONObject.NULL;
        try { return format.getInteger(key); }
        catch (ClassCastException error) { return format.getFloat(key); }
    }
    private EncodedAccessUnits parameters(MediaFormat format) {
        EncodedAccessUnits avc = new EncodedAccessUnits(videoCodec);
        if (format != null) for (String key : new String[]{"csd-0", "csd-1", "csd-2"})
            if (format.containsKey(key)) avc.configuration(copy(format.getByteBuffer(key)));
        return avc;
    }
    private static byte[] copy(ByteBuffer source) {
        ByteBuffer value = source.duplicate(); byte[] bytes = new byte[value.remaining()]; value.get(bytes); return bytes;
    }
    private void drainLoop() {
        EncodedAccessUnits avc = new EncodedAccessUnits(videoCodec);
        List<byte[]> codecConfigurations = new ArrayList<>();
        ByteArrayOutputStream partial = new ByteArrayOutputStream(); long partialPts = -1;
        boolean waitingIdr = true; long lastPts = -1;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (running.get()) {
                byte[] bytes = null; int flags = 0; long pts = 0, revision;
                synchronized (codecLock) {
                    revision = syncRevision.get();
                    if (syncRequested.getAndSet(false)) {
                        avc = parameters(outputFormat); partial.reset(); partialPts = -1;
                        // 只重载本实例收到的参数集；新实例不继承旧编码器的 SPS/PPS。
                        for (byte[] configuration : codecConfigurations) avc.configuration(configuration);
                        Bundle request = new Bundle(); request.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                        codec.setParameters(request); waitingIdr = true;
                    }
                    int index = codec.dequeueOutputBuffer(info, 10_000);
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        outputFormat = codec.getOutputFormat();
                        EncoderSelection.validateOutput(outputFormat, videoCodec, width, height);
                        actualOutputMime = outputFormat.containsKey(MediaFormat.KEY_MIME)
                                ? outputFormat.getString(MediaFormat.KEY_MIME) : null;
                        observedFormat = outputFormat;
                        freshFps = !parametersChanged || !java.util.Objects.equals(previousOutputFps,
                                observedNumber(outputFormat, MediaFormat.KEY_FRAME_RATE));
                        freshBitrate = !parametersChanged || !java.util.Objects.equals(previousOutputBitrate,
                                observedNumber(outputFormat, MediaFormat.KEY_BIT_RATE));
                        if (outputFormat.containsKey(MediaFormat.KEY_WIDTH) && outputFormat.getInteger(MediaFormat.KEY_WIDTH) != width ||
                            outputFormat.containsKey(MediaFormat.KEY_HEIGHT) && outputFormat.getInteger(MediaFormat.KEY_HEIGHT) != height)
                            throw new IllegalStateException("编码器实际输出尺寸与协商不一致");
                        codecConfigurations.clear();
                        avc = parameters(outputFormat); partial.reset(); partialPts = -1;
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
                if (bytes == null || revision != syncRevision.get()) continue;
                if ((flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                if (partial.size() != 0 || (flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) {
                    if (partialPts == -1) partialPts = pts;
                    if (partialPts != pts || partial.size() + bytes.length > 4 * 1024 * 1024) throw new IllegalStateException("Invalid partial access unit");
                    partial.write(bytes, 0, bytes.length);
                    if ((flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) continue;
                    bytes = partial.toByteArray(); partial.reset(); partialPts = -1;
                }
                boolean configuration = (flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (configuration) {
                    for (int n = codecConfigurations.size() - 1; n >= 0; n--)
                        if (Arrays.equals(codecConfigurations.get(n), bytes)) codecConfigurations.remove(n);
                    codecConfigurations.add(bytes.clone());
                }
                AvcAccessUnits.Unit unit = avc.normalize(bytes, configuration, (flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0);
                if (unit == null) continue;
                if (pts <= lastPts) pts = lastPts + 1;
                lastPts = pts;
                if (waitingIdr && !unit.idr) continue;
                if (unit.idr) waitingIdr = false;
                synchronized (codecLock) {
                    if (revision != syncRevision.get() || !running.get()) continue;
                    if (!frames.offer(new Frame(unit.bytes, pts, unit.idr, revision))) {
                        frames.clear(); waitingIdr = true; syncRequested.set(true);
                    }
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
        if (failure != null || !running.get()) return -1;
        Frame frame = frames.poll(20, TimeUnit.MILLISECONDS);
        if (frame == null) return running.get() ? 0 : -1;
        if (!running.get()) return -1;
        if (frame.revision != syncRevision.get()) return 0;
        if (frame.idr && firstIdrPts < 0) { firstIdrPts = frame.pts; firstIdrAtNanos = System.nanoTime(); }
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
