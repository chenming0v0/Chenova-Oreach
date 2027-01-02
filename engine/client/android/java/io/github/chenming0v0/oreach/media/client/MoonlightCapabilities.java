// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import com.limelight.binding.video.MediaCodecHelper;
import com.limelight.nvstream.jni.MoonBridge;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MoonlightCapabilities {
    private static final int[] FRAME_RATES = {30, 60, 90, 120, 144};
    static MediaCodecInfo selected() {
        MediaCodecInfo info = MediaCodecHelper.findProbableSafeDecoder("video/avc", MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
        return info != null ? info : MediaCodecHelper.findFirstDecoder("video/avc");
    }
    static boolean supports(MediaCodecInfo info, int width, int height, int fps) {
        if (info == null || info.isEncoder()) return false;
        try {
            MediaCodecInfo.VideoCapabilities caps = info.getCapabilitiesForType("video/avc").getVideoCapabilities();
            return caps != null && width % caps.getWidthAlignment() == 0 && height % caps.getHeightAlignment() == 0 &&
                    caps.areSizeAndRateSupported(width, height, fps);
        } catch (RuntimeException error) { return false; }
    }
    /** 在协议配置前保存选择，setup 复用同一实现与尺寸对应的 RFI 判断。 */
    static final class Selection {
        final MediaCodecInfo decoder;
        final int width, height, fps, capabilities;
        final String forcedCodec;
        Selection(MediaCodecInfo decoder, int width, int height, int fps, String forcedCodec) {
            this.decoder = decoder; this.width = width; this.height = height; this.fps = fps;
            this.forcedCodec = forcedCodec;
            capabilities = MediaCodecHelper.decoderSupportsRefFrameInvalidationAvc(decoder.getName(), height)
                    ? MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AVC : 0;
        }
        boolean matches(int width, int height, int fps, String forcedCodec) {
            return this.width == width && this.height == height && this.fps == fps && this.forcedCodec.equals(forcedCodec);
        }
    }
    static synchronized Selection select(String forcedCodec, int width, int height, int fps) {
        DecoderEnvironment.initialize();
        MediaCodecInfo decoder = null;
        if (forcedCodec.isEmpty()) decoder = selected();
        else {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (info.getName().equals(forcedCodec)) { decoder = info; break; }
            }
        }
        if (!supports(decoder, width, height, fps))
            throw new IllegalArgumentException("H.264 decoder 不支持请求的尺寸/fps: " + forcedCodec);
        return new Selection(decoder, width, height, fps, forcedCodec);
    }
    /** 应用内部精确查询；不向冻结 v1 capability 增加字段。 */
    public static synchronized String modeEvidence(int width, int height) throws Exception {
        DecoderEnvironment.initialize();
        MediaCodecInfo info = selected();
        JSONArray modes = new JSONArray();
        boolean envelopeOpen = true;
        for (int fps : FRAME_RATES) {
            boolean declared = supports(info, width, height, fps);
            envelopeOpen &= declared;
            boolean supported = declared && envelopeOpen;
            modes.put(new JSONObject().put("width", width).put("height", height).put("fps", fps)
                    .put("implementation", info == null ? "" : info.getName()).put("supported", supported)
                    .put("device_declared", declared)
                    .put("reason", supported ? JSONObject.NULL : declared ? "v1 包络因较低候选不支持而收紧" : "上游选中的 H264 decoder 不支持该精确模式"));
        }
        return modes.toString();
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
        MediaCodecInfo info = selected();
        if (info != null) {
            int[][] envelopes = {
                {1280, 720},
                {3840, 2160},
                {2160, 3840},
                {1920, 1080},
                {1080, 1920},
                {720, 1280},
            };
            for (int[] size : envelopes) {
                int width = size[0], height = size[1];
                int fps = 0;
                for (int candidate : FRAME_RATES) {
                    if (!supports(info, width, height, candidate)) break;
                    fps = candidate;
                }
                if (fps != 0) codecs.put(new JSONObject().put("codec", "h264").put("max_width", width)
                        .put("max_height", height).put("max_fps", fps).put("bit_depths", new JSONArray().put(8))
                        .put("hdr", false).put("hardware", hardware(info)).put("implementation", info.getName()));
            }
        }
        return capabilitiesPayload(codecs);
    }
    static synchronized String capabilities(int width, int height) throws Exception {
        DecoderEnvironment.initialize();
        JSONArray codecs = new JSONArray();
        // 公布上游默认选中的实现，能力查询与 setup 使用同一选择算法。
        MediaCodecInfo info = selected();
        if (info != null) {
            int fps = 0;
            // v1 包络只发布同一实现连续支持的产品候选；遇到空洞即收紧。
            for (int candidate : FRAME_RATES) {
                if (!supports(info, width, height, candidate)) break;
                fps = candidate;
            }
            if (fps != 0) codecs.put(new JSONObject().put("codec", "h264").put("max_width", width)
                    .put("max_height", height).put("max_fps", fps).put("bit_depths", new JSONArray().put(8))
                    .put("hdr", false).put("hardware", hardware(info)).put("implementation", info.getName()));
        }
        return capabilitiesPayload(codecs);
    }
    private static String capabilitiesPayload(JSONArray codecs) throws Exception {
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
