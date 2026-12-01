// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaCodec;
import android.media.MediaFormat;
import org.json.JSONObject;

/** 当前解码代次的首份可验证输出；状态只在 renderer 的 stampsLock 下写入。 */
final class StreamOutputObservation {
    private final MoonlightRenderer renderer;
    private Format format;
    private long frame, pts, monotonicUs, nextQueryNs;
    private boolean querying;

    StreamOutputObservation(MoonlightRenderer renderer) { this.renderer = renderer; }
    Snapshot snapshot() { return renderer.observationSnapshot(); }

    void clearLocked() {
        format = null;
        frame = pts = monotonicUs = nextQueryNs = 0;
        querying = false;
    }
    boolean beginQueryLocked() {
        if (format != null || querying) return false;
        long now = System.nanoTime();
        if (now < nextQueryNs) return false;
        querying = true;
        // 格式尚不可用时限制重试频率；只有真实呈现回调才能触发下一次查询。
        nextQueryNs = now + 250_000_000L;
        return true;
    }
    boolean finishQueryLocked(Format value, long frame, long pts, long ns) {
        querying = false;
        if (format != null || value == null) return false;
        format = value;
        if (value.invalid) return true;
        this.frame = frame;
        this.pts = pts;
        monotonicUs = ns / 1000;
        return false;
    }
    Snapshot snapshotLocked(long serial, boolean current) {
        return new Snapshot(serial, current && format != null && !format.invalid ? format : null,
                frame, pts, monotonicUs);
    }

    /** 此调用必须位于 recoveryMonitor/stampsLock 外，返回后仍需核验原代次。 */
    static Format readFormat(MediaCodec codec) {
        try { return fromFormat(codec.getOutputFormat(), codec.getName()); }
        catch (RuntimeException unavailable) { return null; }
    }
    static Format fromFormat(MediaFormat value, String implementation) {
        if (value == null || implementation == null || implementation.isEmpty() ||
                !value.containsKey(MediaFormat.KEY_WIDTH) || !value.containsKey(MediaFormat.KEY_HEIGHT)) return null;
        try {
            int width = value.getInteger(MediaFormat.KEY_WIDTH), height = value.getInteger(MediaFormat.KEY_HEIGHT);
            if (width <= 0 || height <= 0) return Format.invalid();
            boolean left = value.containsKey("crop-left"), right = value.containsKey("crop-right");
            boolean top = value.containsKey("crop-top"), bottom = value.containsKey("crop-bottom");
            if (!(left || right || top || bottom)) return new Format(width, height, width, height, implementation);
            if (!(left && right && top && bottom)) return null;
            int l = value.getInteger("crop-left"), r = value.getInteger("crop-right");
            int t = value.getInteger("crop-top"), b = value.getInteger("crop-bottom");
            if (l < 0 || t < 0 || r < l || b < t || r >= width || b >= height) return Format.invalid();
            return new Format(width, height, r - l + 1, b - t + 1, implementation);
        } catch (RuntimeException unavailable) { return null; }
    }
    static final class Format {
        final int codedWidth, codedHeight, visibleWidth, visibleHeight;
        final String implementation;
        final boolean invalid;
        Format(int width, int height, int visibleWidth, int visibleHeight, String implementation) {
            codedWidth = width; codedHeight = height;
            this.visibleWidth = visibleWidth; this.visibleHeight = visibleHeight;
            this.implementation = implementation;
            invalid = width <= 0 || height <= 0;
        }
        static Format invalid() { return new Format(0, 0, 0, 0, ""); }
    }
    static final class Snapshot {
        final long serial, frame, pts, monotonicUs;
        final Format format;
        Snapshot(long serial, Format format, long frame, long pts, long monotonicUs) {
            this.serial = serial; this.format = format; this.frame = frame;
            this.pts = pts; this.monotonicUs = monotonicUs;
        }
        static Snapshot pending(long serial) { return new Snapshot(serial, null, 0, 0, 0); }
        String json(long owner, long mediaId, long wireMediaId, long generation) {
            // JNI long 保留 uint64 的原始位；身份数值不得经过 double 或 int 截断。
            StringBuilder json = new StringBuilder(512).append("{\"schema_version\":2,\"owner\":")
                    .append(Long.toUnsignedString(owner)).append(",\"native_context\":{\"media_id\":")
                    .append(Long.toUnsignedString(mediaId)).append(",\"wire_media_id\":")
                    .append(Long.toUnsignedString(wireMediaId)).append(",\"generation\":")
                    .append(Long.toUnsignedString(generation)).append("},\"decoder_serial\":").append(serial);
            if (format == null) return json.append(",\"decoder\":null,\"first_presented\":null}").toString();
            json.append(",\"decoder\":{\"source\":\"mediacodec_output_format\",\"frame_index\":")
                    .append(Long.toUnsignedString(frame)).append(",\"pts_us\":").append(pts)
                    .append(",\"coded_width\":").append(format.codedWidth).append(",\"coded_height\":").append(format.codedHeight)
                    .append(",\"visible_width\":").append(format.visibleWidth).append(",\"visible_height\":").append(format.visibleHeight)
                    .append(",\"implementation\":").append(JSONObject.quote(format.implementation))
                    .append("},\"first_presented\":{\"frame_index\":").append(Long.toUnsignedString(frame))
                    .append(",\"pts_us\":").append(pts).append(",\"monotonic_us\":").append(monotonicUs).append("}}");
            return json.toString();
        }
    }
}
