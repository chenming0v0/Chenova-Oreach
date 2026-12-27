// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** 声明查询与真实 configure 共用精确 H264/Surface/Baseline 校验。 */
public final class EncoderSelection {
    public static final int DEFAULT_WIDTH = 1280, DEFAULT_HEIGHT = 720, DEFAULT_FPS = 30, DEFAULT_BITRATE_KBPS = 8000;
    public static final int MAX_BITRATE_KBPS = 500000;
    public static final int MAX_BITRATE_BPS = MAX_BITRATE_KBPS * 1000;
    private static final int[] FRAME_RATES = {30, 60, 90, 120, 144};

    public static boolean supports(MediaCodecInfo info, int width, int height, int fps, int bitrateBps) {
        if (info == null || !info.isEncoder()) return false;
        try {
            MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType("video/avc");
            boolean surface = false, baseline = false;
            for (int color : caps.colorFormats) surface |= color == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface;
            for (MediaCodecInfo.CodecProfileLevel level : caps.profileLevels)
                baseline |= level.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline;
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
        List<MediaCodecInfo> result = new ArrayList<>();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if ((requiredName == null || requiredName.equals(info.getName())) && supports(info, width, height, fps, bitrateBps)) result.add(info);
        }
        return result;
    }
    public static boolean hardware(MediaCodecInfo info) {
        return Build.VERSION.SDK_INT >= 29 && info.isHardwareAccelerated() && !info.isSoftwareOnly();
    }
    public static String modeReason(MediaCodecInfo info, int width, int height, int fps, float sourceRefreshRate) {
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192) return "分辨率超出支持范围";
        boolean candidate = false;
        for (int value : FRAME_RATES) candidate |= fps == value;
        if (!candidate) return "产品目录尚未开放该帧率";
        if (fps > DEFAULT_FPS && Build.VERSION.SDK_INT < 29) return "旧系统缺少公开 Surface 帧率限制通路";
        if (fps > DEFAULT_FPS && (!Float.isFinite(sourceRefreshRate) || sourceRefreshRate < fps)) return "源显示当前刷新率低于请求帧率或未知";
        if (!supports(info, width, height, fps, DEFAULT_BITRATE_KBPS * 1000)) return "编码器未声明支持该精确模式和默认码率";
        return null;
    }
    public static JSONArray modes(MediaCodecInfo info, int width, int height, float sourceRefreshRate, int configuredFps) throws Exception {
        JSONArray result = new JSONArray();
        for (int fps : FRAME_RATES) {
            String reason = modeReason(info, width, height, fps, sourceRefreshRate);
            result.put(new JSONObject().put("width", width).put("height", height).put("fps", fps)
                    .put("encoder_name", info.getName()).put("hardware", hardware(info))
                    .put("level", reason == null && fps == configuredFps ? "ConfigureAccepted" : "DeviceDeclared")
                    .put("unsupported_reason", reason == null ? JSONObject.NULL : reason));
        }
        return result;
    }
    private static JSONObject envelope(MediaCodecInfo info, int width, int height, float sourceRefreshRate) throws Exception {
        int maximum = 0;
        for (int fps : FRAME_RATES) {
            if (modeReason(info, width, height, fps, sourceRefreshRate) != null) break;
            maximum = fps;
        }
        if (maximum == 0) return null;
        return new JSONObject().put("codec", "h264").put("max_width", width).put("max_height", height)
                .put("max_fps", maximum).put("bit_depths", new JSONArray().put(8)).put("hdr", false)
                .put("hardware", hardware(info)).put("implementation", info.getName());
    }
    public static JSONArray envelopes(MediaCodecInfo info, int width, int height, float refreshRate) throws Exception {
        JSONArray result = new JSONArray();
        JSONObject nativeMode = envelope(info, width, height, refreshRate);
        if (nativeMode != null) result.put(nativeMode);
        if (width != DEFAULT_WIDTH || height != DEFAULT_HEIGHT) {
            JSONObject fallback = envelope(info, DEFAULT_WIDTH, DEFAULT_HEIGHT, refreshRate);
            if (fallback != null) result.put(fallback);
        }
        return result;
    }
    private EncoderSelection() {}
}
