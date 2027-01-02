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
    static String mime(String codec) {
        switch (codec) {
            case "h264": return "video/avc";
            case "hevc": return "video/hevc";
            case "av1": return "video/av01";
            default: throw new IllegalArgumentException("不支持的 codec: " + codec);
        }
    }
    static MediaCodecInfo selected(String codec) {
        String mime = mime(codec);
        int profile = "h264".equals(codec) ? MediaCodecInfo.CodecProfileLevel.AVCProfileHigh :
                "hevc".equals(codec) ? MediaCodecInfo.CodecProfileLevel.HEVCProfileMain :
                MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8;
        MediaCodecInfo info = MediaCodecHelper.findProbableSafeDecoder(mime, profile);
        if (info == null && "h264".equals(codec)) info = MediaCodecHelper.findFirstDecoder(mime);
        return info;
    }
    static MediaCodecInfo selected() { return selected("h264"); }
    static boolean supports(MediaCodecInfo info, String codec, int width, int height, int fps) {
        if (info == null || info.isEncoder()) return false;
        try {
            MediaCodecInfo.VideoCapabilities caps = info.getCapabilitiesForType(mime(codec)).getVideoCapabilities();
            return caps != null && width % caps.getWidthAlignment() == 0 && height % caps.getHeightAlignment() == 0 &&
                    caps.areSizeAndRateSupported(width, height, fps);
        } catch (RuntimeException error) { return false; }
    }
    private static boolean eligible(MediaCodecInfo info, String codec, int width, int height, int fps) {
        if (!supports(info, codec, width, height, fps)) return false;
        if ("h264".equals(codec)) return true;
        boolean cataloguedRate = false;
        for (int candidate : FRAME_RATES) cataloguedRate |= candidate == fps;
        return cataloguedRate && Build.VERSION.SDK_INT >= 29 && hardware(info);
    }
    static boolean supports(MediaCodecInfo info, int width, int height, int fps) {
        return supports(info, "h264", width, height, fps);
    }
    /** 在协议配置前保存选择，setup 复用同一实现与尺寸对应的 RFI 判断。 */
    static final class Selection {
        final MediaCodecInfo decoder;
        final int width, height, fps, capabilities;
        final String codec;
        final int capabilityMask;
        Selection(MediaCodecInfo decoder, int width, int height, int fps, String codec) {
            this.decoder = decoder; this.width = width; this.height = height; this.fps = fps;
            this.codec = codec;
            capabilityMask = "hevc".equals(codec) ? MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_HEVC :
                    "av1".equals(codec) ? MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AV1 :
                    MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AVC;
            if ("hevc".equals(codec)) capabilities = MediaCodecHelper.decoderSupportsRefFrameInvalidationHevc(decoder) ?
                    MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_HEVC : 0;
            else if ("av1".equals(codec)) capabilities = MediaCodecHelper.decoderSupportsRefFrameInvalidationAv1(decoder) ?
                    MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AV1 : 0;
            else capabilities = MediaCodecHelper.decoderSupportsRefFrameInvalidationAvc(decoder.getName(), height)
                    ? MoonBridge.CAPABILITY_REFERENCE_FRAME_INVALIDATION_AVC : 0;
        }
        boolean matches(int width, int height, int fps, String codec) {
            return this.width == width && this.height == height && this.fps == fps && this.codec.equals(codec);
        }
    }
    static synchronized Selection select(String codec, int width, int height, int fps) {
        return select(codec, width, height, fps, "");
    }
    static synchronized Selection select(String codec, int width, int height, int fps, String forcedImplementation) {
        DecoderEnvironment.initialize();
        MediaCodecInfo decoder = selected(codec);
        if (forcedImplementation != null && !forcedImplementation.isEmpty()) {
            decoder = null;
            for (MediaCodecInfo candidate : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (!candidate.isEncoder() && candidate.getName().equals(forcedImplementation) &&
                        eligible(candidate, codec, width, height, fps)) {
                    decoder = candidate;
                    break;
                }
            }
        }
        if (!eligible(decoder, codec, width, height, fps))
            throw new IllegalArgumentException(codec + " decoder 不支持请求的尺寸/fps");
        return new Selection(decoder, width, height, fps, codec);
    }
    public static synchronized String modeEvidence(String codec, int width, int height, int fps) throws Exception {
        DecoderEnvironment.initialize();
        MediaCodecInfo info = selected(codec);
        boolean supported = eligible(info, codec, width, height, fps);
        JSONArray modes = new JSONArray().put(new JSONObject().put("codec", codec).put("width", width).put("height", height).put("fps", fps)
                .put("implementation", info == null ? "" : info.getName()).put("supported", supported)
                .put("device_declared", supported).put("bit_depths", new JSONArray().put(8))
                .put("hdr", false).put("hardware", info != null && hardware(info))
                .put("reason", supported ? JSONObject.NULL : codec + " decoder 不支持该精确模式"));
        return modes.toString();
    }
    public static synchronized String modeEvidence(String codec, int width, int height) throws Exception {
        DecoderEnvironment.initialize();
        MediaCodecInfo info = selected(codec);
        JSONArray modes = new JSONArray();
        boolean envelopeOpen = true;
        for (int fps : FRAME_RATES) {
            boolean declared = eligible(info, codec, width, height, fps);
            if ("h264".equals(codec)) envelopeOpen &= declared;
            boolean supported = "h264".equals(codec) ? declared && envelopeOpen : declared;
            modes.put(new JSONObject().put("codec", codec).put("width", width).put("height", height).put("fps", fps)
                    .put("implementation", info == null ? "" : info.getName()).put("supported", supported)
                    .put("device_declared", declared).put("bit_depths", new JSONArray().put(8))
                    .put("hdr", false).put("hardware", info != null && hardware(info))
                    .put("reason", supported ? JSONObject.NULL : declared ? "v1 包络因较低候选不支持而收紧" : codec + " decoder 不支持该精确模式"));
        }
        return modes.toString();
    }
    public static synchronized String modeEvidence(int width, int height) throws Exception { return modeEvidence("h264", width, height); }
    private static boolean hardware(MediaCodecInfo info) {
        if (Build.VERSION.SDK_INT >= 29) return info.isHardwareAccelerated() && !info.isSoftwareOnly();
        String name = info.getName().toLowerCase(Locale.ROOT);
        return !(name.startsWith("omx.google.") || name.startsWith("c2.android.") ||
                name.startsWith("omx.ffmpeg.") || name.startsWith("avcdecoder"));
    }
    private static void addCodec(JSONArray codecs, String codec, int width, int height) throws Exception {
        MediaCodecInfo info = selected(codec);
        if (info == null) return;
        boolean hardware = hardware(info);
        // For advanced codecs, only advertise Android's explicit hardware classification; older
        // releases cannot reliably distinguish a vendor decoder from a software implementation.
        if (!"h264".equals(codec) && (Build.VERSION.SDK_INT < 29 || !hardware)) return;
        int fps = 0;
        for (int candidate : FRAME_RATES) {
            if (!supports(info, codec, width, height, candidate)) {
                if ("h264".equals(codec)) break;
                continue;
            }
            fps = candidate;
            if (!"h264".equals(codec)) {
                codecs.put(new JSONObject().put("codec", codec).put("max_width", width)
                        .put("max_height", height).put("max_fps", candidate).put("bit_depths", new JSONArray().put(8))
                        .put("hdr", false).put("hardware", true).put("implementation", info.getName()));
            }
        }
        if ("h264".equals(codec) && fps != 0) codecs.put(new JSONObject().put("codec", codec).put("max_width", width)
                .put("max_height", height).put("max_fps", fps).put("bit_depths", new JSONArray().put(8))
                .put("hdr", false).put("hardware", hardware).put("implementation", info.getName()));
    }
    static synchronized String capabilities() throws Exception {
        DecoderEnvironment.initialize();
        JSONArray codecs = new JSONArray();
        int[][] envelopes = {{1280, 720}, {3840, 2160}, {2160, 3840}, {1920, 1080}, {1080, 1920}, {720, 1280}};
        for (int[] size : envelopes) for (String codec : new String[]{"av1", "hevc", "h264"})
            addCodec(codecs, codec, size[0], size[1]);
        return capabilitiesPayload(codecs);
    }
    static synchronized String capabilities(int width, int height) throws Exception {
        DecoderEnvironment.initialize();
        JSONArray codecs = new JSONArray();
        for (String codec : new String[]{"av1", "hevc", "h264"}) addCodec(codecs, codec, width, height);
        return capabilitiesPayload(codecs);
    }
    private static String capabilitiesPayload(JSONArray codecs) throws Exception {
        JSONObject input = new JSONObject();
        for (String key : new String[]{"relative_mouse", "absolute_mouse", "mouse_buttons", "scroll", "raw_keyboard",
                "text", "touch", "tap", "drag", "global_back", "global_home"}) input.put(key, true);
        input.put("requires_accessibility", false);
        JSONObject reason = new JSONObject().put("code", "decoder_unavailable").put("stage", "decode")
                .put("detail", "Moonlight 没有找到支持 SDR/8-bit 的 MediaCodec decoder")
                .put("retryable", false).put("upstream_code", JSONObject.NULL);
        return new JSONObject().put("compiled", true).put("available", codecs.length() > 0)
                .put("reason", codecs.length() > 0 ? JSONObject.NULL : reason).put("permissions", new JSONArray())
                .put("max_sessions", 1).put("codecs", codecs).put("input", input)
                .put("audio", AudioOutput.capabilities()).put("displays", new JSONArray()).toString();
    }
    private MoonlightCapabilities() {}
}
