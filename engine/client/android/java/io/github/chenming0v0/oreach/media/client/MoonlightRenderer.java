// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaCodec;
import android.os.Handler;
import android.view.Surface;
import com.limelight.binding.video.CrashListener;
import com.limelight.binding.video.MediaCodecDecoderRenderer;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.PreferenceConfiguration;
import java.util.LinkedHashMap;
import java.util.Map;

/** 解码、配置、恢复及输出循环全部继承上游；此处只连接真实呈现事件和原始帧标识。 */
final class MoonlightRenderer extends MediaCodecDecoderRenderer {
    private final DecoderEvents events;
    private final Surface surface;
    private final Handler callbacks;
    private final int colorspace;
    private final Object stampsLock = new Object();
    private final Map<Long, Stamp> stamps = new LinkedHashMap<>();
    private final Map<Long, Long> earlyRenders = new LinkedHashMap<>();
    private boolean submitting;
    private MediaCodec observedCodec;
    private int observedRecoveries = -1;
    private volatile boolean accepting = true;
    private static final class Stamp {
        final long frame, pts;
        Stamp(long frame, long pts) { this.frame = frame; this.pts = pts; }
    }

    MoonlightRenderer(DecoderPlatform platform, PreferenceConfiguration prefs, CrashListener crash,
                      String glRenderer, Surface surface, DecoderEvents events, Handler callbacks, int colorspace) {
        super(platform, prefs, crash, 0, false, false, glRenderer,
                text -> { throw new IllegalStateException("性能浮层未启用"); });
        this.surface = surface;
        this.events = events;
        this.callbacks = callbacks;
        this.colorspace = colorspace;
    }
    @Override public int getPreferredColorSpace() { return colorspace; }

    @Override public int initializeDecoder(boolean throwOnCodecError) {
        int result = super.initializeDecoder(throwOnCodecError);
        if (result == 0) observeCodec();
        return result;
    }

    private void observeCodec() {
        // 与上游 reset/restart 使用同一监视器，避免在中间状态安装监听器。
        synchronized (MoonlightAccess.recoveryMonitor(this)) {
            MediaCodec codec = MoonlightAccess.codec(this);
            int recoveries = MoonlightAccess.recoveries(this);
            synchronized (stampsLock) {
                if (codec == observedCodec && recoveries == observedRecoveries) return;
                stamps.clear();
                earlyRenders.clear();
                observedCodec = codec;
                observedRecoveries = recoveries;
                codec.setOnFrameRenderedListener(this::onRendered, callbacks);
            }
        }
    }

    int submitPicture(byte[] bytes, long frame, long pts, int frameType, long receiveUs, long enqueueUs) {
        observeCodec();
        long before = MoonlightAccess.timestamp(this);
        synchronized (stampsLock) { submitting = true; }
        int result;
        try {
            // 上游可能等待输出线程执行恢复；调用期间不得持有回调锁。
            result = super.submitDecodeUnit(bytes, bytes.length, MoonBridge.BUFFER_TYPE_PICDATA,
                    (int) frame, frameType, (char) 0, receiveUs, enqueueUs);
        } finally {
            synchronized (stampsLock) {
                submitting = false;
                long timestamp = MoonlightAccess.timestamp(this);
                if (timestamp != before && accepting) {
                    Stamp stamp = new Stamp(frame, pts);
                    Long rendered = earlyRenders.remove(timestamp);
                    if (rendered != null) report(stamp, rendered);
                    else {
                        // 未呈现票据有界回收，不触发解码重置或伪造完成事件。
                        if (stamps.size() >= 512) stamps.remove(stamps.keySet().iterator().next());
                        stamps.put(timestamp, stamp);
                    }
                }
                earlyRenders.clear();
            }
        }
        observeCodec();
        return result;
    }

    private void onRendered(MediaCodec source, long timestamp, long ns) {
        synchronized (stampsLock) {
            if (!accepting || source != observedCodec || !surface.isValid()) return;
            Stamp stamp = stamps.remove(timestamp);
            if (stamp != null) report(stamp, ns);
            else if (submitting && earlyRenders.size() < 512) earlyRenders.put(timestamp, ns);
        }
    }
    private void report(Stamp stamp, long ns) {
        if (!accepting || !surface.isValid()) return;
        // 上游没有逐帧 dequeue 钩子；真实呈现证明该帧已解码，按原始标识补发事件5。
        events.decoded(stamp.frame, stamp.pts);
        events.presented(stamp.frame, stamp.pts, ns);
    }

    void silence() { accepting = false; }
    void awaitCallbacks() { synchronized (stampsLock) { stamps.clear(); } }
}
