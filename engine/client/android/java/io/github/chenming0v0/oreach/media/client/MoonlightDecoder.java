// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaCodecInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.PreferenceConfiguration;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** sink 生命周期及数据形状适配；不持有 MediaCodec 输入/输出队列或 SPS 状态机。 */
final class MoonlightDecoder {
    private final Surface surface;
    private final DecoderEvents events;
    private final Object lifecycle = new Object();
    private volatile MoonlightRenderer renderer;
    private MoonlightCapabilities.Selection selection;
    private HandlerThread callbacks;
    private volatile boolean stopping;
    private boolean started, joined, surfaceReported;
    private volatile String lastError = "", decoderName = "";
    private volatile long decoded;
    private final java.util.concurrent.atomic.AtomicBoolean crashReported = new java.util.concurrent.atomic.AtomicBoolean();

    MoonlightDecoder(Surface surface, DecoderEvents events) { this.surface = surface; this.events = events; }
    String lastError() { return lastError; }
    String decoderName() { return decoderName; }
    long decodedCount() {
        MoonlightRenderer current = renderer;
        return current == null ? decoded : MoonlightAccess.outputs(current);
    }
    private int fail(String detail) { lastError = detail; return -12; }
    private void crashed(Exception error) {
        if (!crashReported.compareAndSet(false, true)) return;
        lastError = error.toString();
        events.failed(-12, "decode", lastError);
        stop();
    }

    private MoonlightCapabilities.Selection prepare(int width, int height, int fps, String codec, String forcedImplementation) {
        if (selection == null) selection = MoonlightCapabilities.select(codec, width, height, fps, forcedImplementation);
        else if (!selection.matches(width, height, fps, codec) ||
                (!forcedImplementation.isEmpty() && !selection.decoder.getName().equals(forcedImplementation)))
            throw new IllegalStateException("decoder 配置与协议能力查询不一致");
        return selection;
    }
    int capabilities(int width, int height, int fps, String codec) {
        return capabilities(width, height, fps, codec, "");
    }
    int capabilities(int width, int height, int fps, String codec, String forcedImplementation) {
        synchronized (lifecycle) {
            if (renderer != null || stopping) return fail("decoder 能力查询状态无效");
            try { return prepare(width, height, fps, codec, forcedImplementation).capabilities; }
            catch (RuntimeException e) { return fail(e.toString()); }
        }
    }

    int setup(int width, int height, int fps, int colorspace, String codec) {
        return setup(width, height, fps, colorspace, codec, "");
    }
    int setup(int width, int height, int fps, int colorspace, String codec, String forcedImplementation) {
        synchronized (lifecycle) {
            if (renderer != null || stopping) return fail("decoder setup 状态无效");
            if (!surface.isValid()) return fail("Surface 已失效");
            try {
                MoonlightCapabilities.Selection prepared = prepare(width, height, fps, codec, forcedImplementation);
                String glRenderer = DecoderEnvironment.initialize();
                PreferenceConfiguration prefs = new PreferenceConfiguration();
                prefs.width = width; prefs.height = height; prefs.fps = fps;
                prefs.videoFormat = "av1".equals(prepared.codec) ? PreferenceConfiguration.FormatOption.FORCE_AV1 :
                        "hevc".equals(prepared.codec) ? PreferenceConfiguration.FormatOption.FORCE_HEVC :
                        PreferenceConfiguration.FormatOption.FORCE_H264;
                // 请求值同时交给显示合成器；实际刷新率与呈现节奏仍由设备和上游 Pacer 决定。
                DecoderPlatform.requestFrameRate(surface, fps);
                callbacks = new HandlerThread("Oreach-Moonlight-presented");
                callbacks.start();
                // 上游 preferredDecoders 是全局表；构造期间固定为协议配置前已选定的实现。
                synchronized (MoonlightCapabilities.class) {
                    List<String> preferred = MoonlightAccess.preferred();
                    List<String> saved = new ArrayList<>(preferred);
                    try {
                        preferred.clear(); preferred.add(prepared.decoder.getName());
                        renderer = new MoonlightRenderer(DecoderInitializationProvider.platform(), prefs, this::crashed,
                                glRenderer, surface, events, new Handler(callbacks.getLooper()), colorspace);
                    } finally { preferred.clear(); preferred.addAll(saved); }
                }
                MediaCodecInfo selected = MoonlightAccess.decoder(renderer, prepared.codec);
                if (selected == null || !selected.getName().equals(prepared.decoder.getName()) ||
                        (renderer.getCapabilities() & prepared.capabilityMask) != prepared.capabilities)
                    return fail("Moonlight decoder 与协议声明的 RFI 能力不一致");
                decoderName = selected.getName();
                renderer.setRenderTarget(DecoderPlatform.holder(VideoFrameFeed.decoderSurface(surface), width, height));
                int format = "av1".equals(prepared.codec) ? MoonBridge.VIDEO_FORMAT_AV1_MAIN8 :
                        "hevc".equals(prepared.codec) ? MoonBridge.VIDEO_FORMAT_H265 : MoonBridge.VIDEO_FORMAT_H264;
                int result = renderer.setup(format, width, height, fps);
                if (result != 0) return fail("Moonlight setup=" + result + " decoder=" + decoderName);
                MediaCodecInfo actual = MoonlightAccess.codec(renderer).getCodecInfo();
                if (!MoonlightCapabilities.supports(actual, prepared.codec, width, height, fps))
                    return fail("实际配置的 decoder 不支持请求的尺寸/fps");
                decoderName = actual.getName();
                if (stopping) { renderer.prepareForStop(); return fail("decoder setup 已取消"); }
                return 0;
            } catch (RuntimeException e) { return fail(e.toString()); }
        }
    }

    int start() {
        synchronized (lifecycle) {
            if (renderer == null || started || stopping) return fail("decoder start 状态无效");
            try {
                renderer.start();
                // 尚未允许 submit，此时输出线程没有图像输入；先安装异常出口再返回 start。
                MoonlightAccess.thread(renderer).setUncaughtExceptionHandler((thread, error) ->
                        crashed(error instanceof Exception ? (Exception) error : new RuntimeException(error)));
                started = true;
                return 0;
            }
            catch (RuntimeException e) { return fail(e.toString()); }
        }
    }

    /** JNI 字节只在当前调用复制；上游每帧需要一个 PICDATA，多 slice 必须合并提交。 */
    int submit(ByteBuffer borrowed, long frame, long pts, boolean keyFrame) {
        if (stopping) return 0;
        synchronized (lifecycle) {
            if (stopping) return 0;
            if (!surface.isValid()) {
                stop();
                if (!surfaceReported) { surfaceReported = true; events.surfaceLost(); }
                return 0;
            }
            if (selection == null) return fail("decoder 尚未选择 codec");
            AnnexBUnits units;
            try { units = AnnexBUnits.copy(borrowed, selection.codec, keyFrame); }
            catch (IllegalArgumentException e) { events.needIdr(); return 1; }
            try {
                int frameType = units.idr ? MoonBridge.FRAME_TYPE_IDR : MoonBridge.FRAME_TYPE_PFRAME;
                long now = SystemClock.uptimeMillis() * 1000;
                for (AnnexBUnits.Parameter parameter : units.parameters) {
                    int result = renderer.submitDecodeUnit(parameter.bytes, parameter.bytes.length, parameter.type,
                            (int) frame, frameType, (char) 0, now, now);
                    if (result != MoonBridge.DR_OK) return submitted(result);
                }
                // 上游使用本地入队时钟计算延迟；原始 sink PTS 由票据保存并在真实呈现时还原。
                return submitted(renderer.submitPicture(units.picture, frame, pts, frameType, now, now));
            } catch (RuntimeException e) { return fail(e.toString()); }
        }
    }
    private int submitted(int result) {
        if (stopping) return 0;
        if (result == MoonBridge.DR_NEED_IDR) { events.needIdr(); return 1; }
        return result == MoonBridge.DR_OK ? 0 : fail("Moonlight submit=" + result);
    }

    // 不等待 lifecycle 锁：上游的阻塞 dequeue 必须先看到 stopping 才能让 submit 返回。
    void stop() {
        stopping = true;
        MoonlightRenderer current = renderer;
        if (current != null) { current.silence(); current.prepareForStop(); }
    }
    private void joinRenderer() {
        if (renderer != null && !joined && MoonlightAccess.thread(renderer) != null) {
            renderer.stop();
            if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("decoder join 被中断，可重试 cleanup");
            joined = true;
        }
        if (renderer != null) renderer.awaitCallbacks();
    }
    void detachSurface() {
        stop();
        synchronized (lifecycle) { joinRenderer(); }
    }
    int cleanup() {
        stop();
        synchronized (lifecycle) {
            try {
                joinRenderer();
                if (renderer != null) {
                    decoded = MoonlightAccess.outputs(renderer);
                    if (MoonlightAccess.codec(renderer) != null) renderer.cleanup();
                    renderer = null;
                }
                if (callbacks != null) {
                    callbacks.quitSafely(); callbacks.join(); callbacks = null;
                }
                return 0;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); return fail("呈现线程 join 被中断，可重试 cleanup");
            } catch (RuntimeException e) { return fail("decoder cleanup: " + e); }
        }
    }
}
