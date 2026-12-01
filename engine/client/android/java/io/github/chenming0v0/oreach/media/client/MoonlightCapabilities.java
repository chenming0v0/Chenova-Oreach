// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import com.limelight.binding.video.MediaCodecHelper;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

final class MoonlightCapabilities {
    static MediaCodecInfo selected() {
        MediaCodecInfo info = MediaCodecHelper.findProbableSafeDecoder("video/avc", MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
        return info != null ? info : MediaCodecHelper.findFirstDecoder("video/avc");
    }
    static void validateForced(String name, int width, int height, int fps) {
        if (name.isEmpty()) return;
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!info.isEncoder() && info.getName().equals(name)) {
                if (info.getCapabilitiesForType("video/avc").getVideoCapabilities().areSizeAndRateSupported(width, height, fps)) return;
                break;
            }
        }
        throw new IllegalArgumentException("指定的 H.264 decoder 不支持请求: " + name);
    }
    private static boolean hardware(MediaCodecInfo info) {
        if (Build.VERSION.SDK_INT >= 29) return info.isHardwareAccelerated() && !info.isSoftwareOnly();
        String name = info.getName().toLowerCase(Locale.ROOT);
        return !(name.startsWith("omx.google.") || name.startsWith("c2.android.") ||
                name.startsWith("omx.ffmpeg.") || name.startsWith("avcdecoder"));
    }
    static synchronized String capabilities() throws Exception {
        DecoderEnvironment.initialize();
        JSONArray codecs = new JSONArray();
        // 公布上游默认选中的实现，能力查询与 setup 使用同一选择算法。
        MediaCodecInfo info = selected();
        if (info != null) {
            MediaCodecInfo.VideoCapabilities caps = info.getCapabilitiesForType("video/avc").getVideoCapabilities();
            int width = 0, height = 0, fps = 0;
            for (int[] mode : new int[][]{{1280, 720, 30}, {1920, 1080, 60}, {3840, 2160, 60}}) {
                if (caps.areSizeAndRateSupported(mode[0], mode[1], mode[2])) {
                    width = mode[0]; height = mode[1]; fps = mode[2];
                }
            }
            if (width != 0) codecs.put(new JSONObject().put("codec", "h264").put("max_width", width)
                    .put("max_height", height).put("max_fps", fps).put("bit_depths", new JSONArray().put(8))
                    .put("hdr", false).put("hardware", hardware(info)).put("implementation", info.getName()));
        }
        JSONObject input = new JSONObject();
        for (String key : new String[]{"relative_mouse", "absolute_mouse", "mouse_buttons", "scroll", "raw_keyboard",
                "text", "touch", "tap", "drag", "global_back", "global_home"}) input.put(key, true);
        input.put("requires_accessibility", false);
        JSONObject reason = new JSONObject().put("code", "decoder_unavailable").put("stage", "decode")
                .put("detail", "Moonlight 没有找到支持 H.264 SDR 的 MediaCodec decoder")
                .put("retryable", false).put("upstream_code", JSONObject.NULL);
        return new JSONObject().put("compiled", true).put("available", codecs.length() > 0)
                .put("reason", codecs.length() > 0 ? JSONObject.NULL : reason).put("permissions", new JSONArray())
                .put("max_sessions", 1).put("codecs", codecs).put("input", input)
                .put("audio", AudioOutput.capabilities()).put("displays", new JSONArray()).toString();
    }
    private MoonlightCapabilities() {}
}
