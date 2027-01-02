// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import com.limelight.binding.video.MediaCodecDecoderRenderer;
import com.limelight.binding.video.MediaCodecHelper;
import java.lang.reflect.Field;
import java.util.List;

/** 固定 revision 的私有字段边界；字段名由静态检查和独立 R8 keep 规则共同锁定。 */
final class MoonlightAccess {
    private static final Field CODEC = field(MediaCodecDecoderRenderer.class, "videoDecoder");
    private static final Field TIMESTAMP = field(MediaCodecDecoderRenderer.class, "lastTimestampUs");
    private static final Field OUTPUTS = field(MediaCodecDecoderRenderer.class, "numFramesOut");
    private static final Field RECOVERIES = field(MediaCodecDecoderRenderer.class, "codecRecoveryAttempts");
    private static final Field THREAD = field(MediaCodecDecoderRenderer.class, "rendererThread");
    private static final Field RECOVERY_MONITOR = field(MediaCodecDecoderRenderer.class, "codecRecoveryMonitor");
    private static final Field AVC = field(MediaCodecDecoderRenderer.class, "avcDecoder");
    private static final Field HEVC = field(MediaCodecDecoderRenderer.class, "hevcDecoder");
    private static final Field AV1 = field(MediaCodecDecoderRenderer.class, "av1Decoder");
    private static final Field PREFERRED = field(MediaCodecHelper.class, "preferredDecoders");
    private MoonlightAccess() {}
    private static Field field(Class<?> type, String name) {
        try {
            Field value = type.getDeclaredField(name);
            value.setAccessible(true);
            return value;
        } catch (ReflectiveOperationException e) { throw new IllegalStateException("Moonlight 上游字段不匹配: " + name, e); }
    }
    private static Object read(Field field, Object target) {
        try { return field.get(target); }
        catch (IllegalAccessException e) { throw new IllegalStateException(e); }
    }
    static MediaCodec codec(MediaCodecDecoderRenderer renderer) { return (MediaCodec) read(CODEC, renderer); }
    static long timestamp(MediaCodecDecoderRenderer renderer) { return (Long) read(TIMESTAMP, renderer); }
    static long outputs(MediaCodecDecoderRenderer renderer) { return Integer.toUnsignedLong((Integer) read(OUTPUTS, renderer)); }
    static int recoveries(MediaCodecDecoderRenderer renderer) { return (Integer) read(RECOVERIES, renderer); }
    static Thread thread(MediaCodecDecoderRenderer renderer) { return (Thread) read(THREAD, renderer); }
    static Object recoveryMonitor(MediaCodecDecoderRenderer renderer) { return read(RECOVERY_MONITOR, renderer); }
    static MediaCodecInfo avc(MediaCodecDecoderRenderer renderer) { return (MediaCodecInfo) read(AVC, renderer); }
    static MediaCodecInfo decoder(MediaCodecDecoderRenderer renderer, String codec) {
        return (MediaCodecInfo) read("hevc".equals(codec) ? HEVC : "av1".equals(codec) ? AV1 : AVC, renderer);
    }
    @SuppressWarnings("unchecked")
    static List<String> preferred() { return (List<String>) read(PREFERRED, null); }
}
