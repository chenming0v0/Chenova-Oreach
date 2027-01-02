// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Looper;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exact, SDR 8-bit Surface mode selection. Advanced codecs require proven hardware. */
public final class EncoderSelection {
    public static final int DEFAULT_WIDTH = 1280, DEFAULT_HEIGHT = 720, DEFAULT_FPS = 30, DEFAULT_BITRATE_KBPS = 8000;
    public static final int MAX_BITRATE_KBPS = 500000;
    public static final int MAX_BITRATE_BPS = MAX_BITRATE_KBPS * 1000;
    private static final int[] FRAME_RATES = {30, 60, 90, 120, 144};
    private static final String[] CODECS = {"h264", "av1", "hevc"}; // Probe fallback first, not negotiation priority.
    private static final List<ProvenMode> proven = new ArrayList<>();
    private static final class ProvenMode {
        final MediaCodecInfo info; final String codec; final int width, height, fps;
        ProvenMode(MediaCodecInfo info, String codec, int width, int height, int fps) {
            this.info = info; this.codec = codec; this.width = width; this.height = height; this.fps = fps;
        }
    }
    private static final class ProbeTask {
        final String codec; final int width, height, fps; final List<MediaCodecInfo> candidates;
        boolean accepted;
        ProbeTask(String codec, int width, int height, int fps, List<MediaCodecInfo> candidates) {
            this.codec = codec; this.width = width; this.height = height; this.fps = fps; this.candidates = candidates;
        }
    }
    public static String mime(String codec) {
        if ("h264".equals(codec)) return "video/avc";
        if ("hevc".equals(codec)) return "video/hevc";
        if ("av1".equals(codec)) return "video/av01";
        throw new IllegalArgumentException("Unknown video codec: " + codec);
    }
    static int profile(String codec) {
        if ("h264".equals(codec)) return MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline;
        if ("hevc".equals(codec)) return MediaCodecInfo.CodecProfileLevel.HEVCProfileMain;
        if ("av1".equals(codec)) return MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8;
        throw new IllegalArgumentException("Unknown video codec: " + codec);
    }
    static void validateOutput(MediaFormat output, String codec, int width, int height) {
        if (output.containsKey(MediaFormat.KEY_MIME) && !mime(codec).equals(output.getString(MediaFormat.KEY_MIME)) ||
            output.containsKey(MediaFormat.KEY_WIDTH) && output.getInteger(MediaFormat.KEY_WIDTH) != width ||
            output.containsKey(MediaFormat.KEY_HEIGHT) && output.getInteger(MediaFormat.KEY_HEIGHT) != height ||
            output.containsKey(MediaFormat.KEY_PROFILE) && !outputProfileMatches(codec, output.getInteger(MediaFormat.KEY_PROFILE)) ||
            output.containsKey(MediaFormat.KEY_COLOR_TRANSFER) &&
                output.getInteger(MediaFormat.KEY_COLOR_TRANSFER) != MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            throw new IllegalStateException("Encoder output differs from the negotiated SDR 8-bit mode");
    }

    private static boolean outputProfileMatches(String codec, int actual) {
        return actual == profile(codec) || "h264".equals(codec) &&
                actual == MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline;
    }
    public static boolean supports(MediaCodecInfo info, int width, int height, int fps, int bitrateBps) {
        return supports(info, "h264", width, height, fps, bitrateBps);
    }
    public static boolean supports(MediaCodecInfo info, String codec, int width, int height, int fps, int bitrateBps) {
        if (info == null || !info.isEncoder() || (!"h264".equals(codec) && !hardware(info))) return false;
        try {
            MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime(codec));
            boolean surface = false, baseline = false;
            for (int color : caps.colorFormats) surface |= color == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface;
            for (MediaCodecInfo.CodecProfileLevel level : caps.profileLevels)
                baseline |= level.profile == profile(codec);
            MediaCodecInfo.VideoCapabilities video = caps.getVideoCapabilities();
            return surface && baseline && video != null && width > 0 && height > 0 && fps > 0 &&
                    width % video.getWidthAlignment() == 0 && height % video.getHeightAlignment() == 0 &&
                    video.areSizeAndRateSupported(width, height, fps) && video.getBitrateRange().contains(bitrateBps);
        } catch (RuntimeException error) { return false; }
    }
    public static int bitrateBps(int kbps) {
        // Sunshine 已扣除 FEC/音频/开销，编码目标可低于客户端 2000kbps 网络预算下限。
        if (kbps <= 0 || kbps > MAX_BITRATE_KBPS) throw new IllegalArgumentException("编码目标码率须在 1–" + MAX_BITRATE_KBPS + " kbps 内");
        return Math.multiplyExact(kbps, 1000);
    }
    public static List<MediaCodecInfo> candidates(int width, int height, int fps, int bitrateBps, String requiredName) {
        return candidates("h264", width, height, fps, bitrateBps, requiredName);
    }
    public static List<MediaCodecInfo> candidates(String codec, int width, int height, int fps, int bitrateBps, String requiredName) {
        List<MediaCodecInfo> result = new ArrayList<>();
        try {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if ((requiredName == null || requiredName.equals(info.getName())) && supports(info, codec, width, height, fps, bitrateBps)) result.add(info);
            }
            result.sort((left, right) -> Boolean.compare(hardware(right), hardware(left)));
        } catch (RuntimeException error) { /* No device declaration is evidence of successful output. */ }
        return result;
    }
    public static boolean hardware(MediaCodecInfo info) {
        return Build.VERSION.SDK_INT >= 29 && info.isHardwareAccelerated() && !info.isSoftwareOnly();
    }
    public static String modeReason(MediaCodecInfo info, int width, int height, int fps, float sourceRefreshRate) {
        return modeReason(info, "h264", width, height, fps, sourceRefreshRate);
    }
    public static String modeReason(MediaCodecInfo info, String codec, int width, int height, int fps, float sourceRefreshRate) {
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192) return "分辨率超出支持范围";
        boolean candidate = false;
        for (int value : FRAME_RATES) candidate |= fps == value;
        if (!candidate) return "产品目录尚未开放该帧率";
        if (fps > DEFAULT_FPS && Build.VERSION.SDK_INT < 29) return "旧系统缺少公开 Surface 帧率限制通路";
        if (fps > DEFAULT_FPS && (!Float.isFinite(sourceRefreshRate) || sourceRefreshRate < fps)) return "源显示当前刷新率低于请求帧率或未知";
        if (!supports(info, codec, width, height, fps, DEFAULT_BITRATE_KBPS * 1000)) return "编码器未声明支持该精确模式和默认码率";
        return null;
    }
    public static JSONArray modes(MediaCodecInfo info, int width, int height, float sourceRefreshRate, int configuredFps) throws Exception {
        return modes(info, "h264", width, height, sourceRefreshRate, configuredFps);
    }
    public static JSONArray modes(MediaCodecInfo info, String codec, int width, int height, float sourceRefreshRate, int configuredFps) throws Exception {
        JSONArray result = new JSONArray();
        for (int fps : FRAME_RATES) {
            String reason = modeReason(info, codec, width, height, fps, sourceRefreshRate);
            if (reason == null && !wasProbed(info.getName(), codec, width, height, fps)) reason = "精确模式未通过真实编码探测";
            result.put(new JSONObject().put("width", width).put("height", height).put("fps", fps)
                    .put("encoder_name", info.getName()).put("hardware", hardware(info))
                    .put("level", reason == null && fps == configuredFps ? "ConfigureAccepted" : "DeviceDeclared")
                    .put("unsupported_reason", reason == null ? JSONObject.NULL : reason));
        }
        return result;
    }
    public static synchronized boolean wasProbed(String name, String codec, int width, int height, int fps) {
        for (ProvenMode mode : proven)
            if ((name == null || name.equals(mode.info.getName())) && mode.codec.equals(codec) &&
                mode.width == width && mode.height == height && mode.fps == fps) return true;
        return false;
    }
    public static synchronized String probedEncoder(String codec, int width, int height, int fps) {
        for (ProvenMode mode : proven)
            if (mode.codec.equals(codec) && mode.width == width && mode.height == height && mode.fps == fps)
                return mode.info.getName();
        return null;
    }
    /** Runs only before the capture encoder is acquired. No MediaProjection or native callbacks are used. */
    public static synchronized JSONArray probedEnvelopes(int width, int height, float refreshRate) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Codec probes must run off the main thread");
        proven.clear();
        long deadline = System.nanoTime() + 8_000_000_000L;
        int[][] sizes = width == DEFAULT_WIDTH && height == DEFAULT_HEIGHT
                ? new int[][]{{width, height}} : new int[][]{{DEFAULT_WIDTH, DEFAULT_HEIGHT}, {width, height}};
        // Per-codec reservations prevent numerous failed H264/AV1 candidates starving HEVC.
        long[] spentNanos = new long[CODECS.length];
        long perCodecBudget = 2_500_000_000L;
        for (int targetFps : FRAME_RATES) {
            List<ProbeTask> tasks = new ArrayList<>();
            // Discover and probe 30fps before enumerating optional high-fps modes.
            // A failing codec's many aliases/implementations cannot exhaust the budget before another codec is tried.
            for (String codec : CODECS) for (int[] size : sizes) {
                if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted())
                    return envelopes(null, width, height, refreshRate);
                int fps = targetFps;
                List<MediaCodecInfo> eligible = new ArrayList<>();
                for (MediaCodecInfo info : candidates(codec, size[0], size[1], fps, DEFAULT_BITRATE_KBPS * 1000, null))
                    if (modeReason(info, codec, size[0], size[1], fps, refreshRate) == null) eligible.add(info);
                if ("h264".equals(codec) && Build.VERSION.SDK_INT >= 29 && eligible.size() > 1) {
                    // Keep an actual software Baseline fallback reachable after the first hardware failure.
                    MediaCodecInfo software = null;
                    for (MediaCodecInfo info : eligible) if (!hardware(info)) { software = info; break; }
                    if (software != null && hardware(eligible.get(0))) {
                        eligible.remove(software); eligible.add(1, software);
                    }
                }
                if (!eligible.isEmpty()) tasks.add(new ProbeTask(codec, size[0], size[1], fps, eligible));
            }
            boolean remaining = true;
            for (int candidateIndex = 0; remaining; candidateIndex++) {
                remaining = false;
                for (ProbeTask task : tasks) {
                    if (task.fps != targetFps) continue;
                    if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted())
                        return envelopes(null, width, height, refreshRate);
                    if (task.accepted || candidateIndex >= task.candidates.size()) continue;
                    int codecIndex = 0;
                    while (!CODECS[codecIndex].equals(task.codec)) codecIndex++;
                    if (spentNanos[codecIndex] >= perCodecBudget) continue;
                    remaining = true;
                    MediaCodecInfo info = task.candidates.get(candidateIndex);
                    long started = System.nanoTime();
                    long modeDeadline = Math.min(deadline, started + perCodecBudget - spentNanos[codecIndex]);
                    boolean accepted = EncoderProbe.accepts(info, task.codec, task.width, task.height, task.fps,
                            DEFAULT_BITRATE_KBPS * 1000, modeDeadline);
                    spentNanos[codecIndex] += System.nanoTime() - started;
                    if (accepted) {
                        proven.add(new ProvenMode(info, task.codec, task.width, task.height, task.fps));
                        task.accepted = true;
                    }
                }
            }
        }
        return envelopes(null, width, height, refreshRate);
    }
    /** Old entry point intentionally reads only this capture's proven results, never device declarations. */
    public static synchronized JSONArray envelopes(MediaCodecInfo info, int width, int height, float refreshRate) throws Exception {
        JSONArray result = new JSONArray();
        for (ProvenMode mode : proven) {
            if (modeReason(mode.info, mode.codec, mode.width, mode.height, mode.fps, refreshRate) != null) continue;
            result.put(new JSONObject().put("codec", mode.codec).put("max_width", mode.width).put("max_height", mode.height)
                    .put("max_fps", mode.fps).put("bit_depths", new JSONArray().put(8)).put("hdr", false)
                    .put("hardware", hardware(mode.info)).put("implementation", mode.info.getName()));
        }
        return result;
    }
    private EncoderSelection() {}
}
