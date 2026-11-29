// SPDX-License-Identifier: GPL-3.0-only
// 依据 Moonlight Android MediaCodecHelper；来源及修改范围见 SOURCES.md。
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

public final class CodecSelector {
    public static final String AVC = "video/avc";
    private CodecSelector() {}

    static boolean hardware(MediaCodecInfo info) {
        if (Build.VERSION.SDK_INT >= 29) return info.isHardwareAccelerated() && !info.isSoftwareOnly();
        String n = info.getName().toLowerCase(Locale.ROOT);
        return !(n.startsWith("omx.google.") || n.startsWith("c2.android.") ||
                n.startsWith("omx.ffmpeg.") || n.startsWith("avcdecoder"));
    }

    static boolean lowLatency(MediaCodecInfo info) {
        return Build.VERSION.SDK_INT >= 30 && info.getCapabilitiesForType(AVC)
                .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency);
    }

    public static List<MediaCodecInfo> candidates(int width, int height, int fps, String forced) {
        List<MediaCodecInfo> result = new ArrayList<>();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() || (forced != null && !forced.isEmpty() && !info.getName().equals(forced))) continue;
            try {
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(AVC);
                if (caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback) ||
                        caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_TunneledPlayback)) continue;
                if (caps.getVideoCapabilities().areSizeAndRateSupported(width, height, fps)) result.add(info);
            } catch (IllegalArgumentException ignored) { /* 此实现没有 AVC 能力。 */ }
        }
        result.sort(Comparator.comparingInt((MediaCodecInfo i) ->
                (hardware(i) ? 0 : 2) + (lowLatency(i) ? 0 : 1)));
        return result;
    }

    static MediaFormat format(MediaCodecInfo info, int width, int height, int fps, int colorspace, boolean fast) {
        MediaFormat f = MediaFormat.createVideoFormat(AVC, width, height);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(1024 * 1024, width * height * 2));
        f.setInteger(MediaFormat.KEY_COLOR_STANDARD, colorspace == 0 ? MediaFormat.COLOR_STANDARD_BT601_NTSC : MediaFormat.COLOR_STANDARD_BT709);
        f.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        f.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        if (!fast) return f;
        f.setInteger(MediaFormat.KEY_PRIORITY, 0);
        if (Build.VERSION.SDK_INT >= 30 && lowLatency(info)) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        String name = info.getName().toLowerCase(Locale.ROOT);
        // 裁取上游已知厂商字段；配置失败后会以标准格式重新创建解码器。
        if (Build.VERSION.SDK_INT >= 26) {
            if (name.startsWith("omx.qcom") || name.startsWith("c2.qti"))
                f.setInteger("vendor.qti-ext-dec-low-latency.enable", 1);
            else if (name.startsWith("omx.exynos") || name.startsWith("c2.exynos"))
                f.setInteger("vendor.rtc-ext-dec-low-latency.enable", 1);
            else if (name.startsWith("omx.hisi"))
                f.setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1);
        }
        if ((name.startsWith("omx.mtk") || name.startsWith("omx.amlogic")) &&
                !Build.MANUFACTURER.equalsIgnoreCase("xiaomi")) f.setInteger("vdec-lowlatency", 1);
        return f;
    }

    public static String capabilities() throws Exception {
        JSONArray codecs = new JSONArray();
        // 只公布实际满足该尺寸和帧率组合的保守档位，setup 会再次验证精确请求。
        for (MediaCodecInfo info : candidates(1280, 720, 30, null)) {
            int w = 1280, h = 720, fps = 30;
            MediaCodecInfo.VideoCapabilities caps = info.getCapabilitiesForType(AVC).getVideoCapabilities();
            if (caps.areSizeAndRateSupported(1920, 1080, 60)) { w = 1920; h = 1080; fps = 60; }
            if (caps.areSizeAndRateSupported(3840, 2160, 60)) { w = 3840; h = 2160; fps = 60; }
            codecs.put(new JSONObject().put("codec", "h264").put("max_width", w).put("max_height", h)
                    .put("max_fps", fps).put("bit_depths", new JSONArray().put(8)).put("hdr", false)
                    .put("hardware", hardware(info)).put("implementation", info.getName()));
        }
        JSONObject input = new JSONObject();
        for (String key : new String[]{"relative_mouse", "absolute_mouse", "mouse_buttons", "scroll", "raw_keyboard", "text", "touch", "tap", "drag", "global_back", "global_home"}) input.put(key, true);
        input.put("requires_accessibility", false);
        JSONObject reason = new JSONObject().put("code", "decoder_unavailable").put("stage", "decode")
                .put("detail", "没有支持 H.264 SDR 1280x720@30 的 MediaCodec decoder")
                .put("retryable", false).put("upstream_code", JSONObject.NULL);
        return new JSONObject().put("compiled", true).put("available", codecs.length() > 0)
                .put("reason", codecs.length() > 0 ? JSONObject.NULL : reason).put("permissions", new JSONArray())
                .put("max_sessions", 1).put("codecs", codecs).put("input", input)
                .put("audio", AudioOutput.capabilities()).put("displays", new JSONArray()).toString();
    }
}
