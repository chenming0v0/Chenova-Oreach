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
    private final int streamWidth, streamHeight;
    private final Object recoveryMonitor;
    private final Object stampsLock = new Object();
    private final StreamOutputObservation output = new StreamOutputObservation(this);
    private final Map<Long, Stamp> stamps = new LinkedHashMap<>();
    private final Map<Long, Rendered> earlyRenders = new LinkedHashMap<>();
    private boolean submitting;
    private MediaCodec observedCodec;
    private int observedRecoveries = -1;
    private long decoderSerial;
    private volatile boolean accepting = true;
    private static final class Stamp {
        final long frame, pts;
        Stamp(long frame, long pts) { this.frame = frame; this.pts = pts; }
    }
    private static final class Rendered {
        final MediaCodec codec;
        final int recoveries;
        final long ns;
        Rendered(MediaCodec codec, int recoveries, long ns) {
            this.codec = codec; this.recoveries = recoveries; this.ns = ns;
        }
    }

    MoonlightRenderer(DecoderPlatform platform, PreferenceConfiguration prefs, CrashListener crash,
                      String glRenderer, Surface surface, DecoderEvents events, Handler callbacks, int colorspace) {
        super(platform, prefs, crash, 0, false, false, glRenderer,
                text -> { throw new IllegalStateException("性能浮层未启用"); });
        this.surface = surface;
        this.events = events;
        this.callbacks = callbacks;
        this.colorspace = colorspace;
        this.streamWidth = prefs.width; this.streamHeight = prefs.height;
        recoveryMonitor = MoonlightAccess.recoveryMonitor(this);
        events.observing(output);
    }
    @Override public int getPreferredColorSpace() { return colorspace; }

    @Override public int initializeDecoder(boolean throwOnCodecError) {
        int result = super.initializeDecoder(throwOnCodecError);
        if (result == 0) observeCodec();
        return result;
    }

    private long serialFor(MediaCodec codec, int recoveries) {
        if (decoderSerial == 0) return 1;
        if (codec == observedCodec && recoveries == observedRecoveries) return decoderSerial;
        return decoderSerial + Math.max(1L, (long) recoveries - observedRecoveries);
    }
    private void observeCodec() {
        // 与上游 reset/restart 使用同一监视器，锁序始终为 recoveryMonitor → stampsLock。
        synchronized (recoveryMonitor) {
            MediaCodec codec = MoonlightAccess.codec(this);
            int recoveries = MoonlightAccess.recoveries(this);
            synchronized (stampsLock) {
                if (!accepting || codec == null || (codec == observedCodec && recoveries == observedRecoveries)) return;
                decoderSerial = serialFor(codec, recoveries);
                output.clearLocked();
                stamps.clear();
                earlyRenders.clear();
                observedCodec = codec;
                observedRecoveries = recoveries;
                if (VideoFrameFeed.textureTarget(surface)) {
                    codec.setOnFrameRenderedListener(null, null);
                    VideoFrameFeed.decoderChanged(surface, detached -> callbacks.post(() -> {
                        try { useDirectOutput(); } finally { detached.run(); }
                    }));
                } else codec.setOnFrameRenderedListener(this::onRendered, callbacks);
            }
        }
    }

    @Override protected void renderOutputBuffer(int index, long timestampUs, long renderTimeNs) {
        synchronized (recoveryMonitor) {
            MediaCodec codec = MoonlightAccess.codec(this);
            int recoveries = MoonlightAccess.recoveries(this);
            long textureNs = System.nanoTime();
            boolean routed = VideoFrameFeed.queue(surface, textureNs, timestampUs,
                    ns -> callbacks.post(() -> {
                        if (current(codec, recoveries)) onRendered(codec, timestampUs, ns);
                    }));
            super.renderOutputBuffer(index, timestampUs, routed ? textureNs : renderTimeNs);
        }
    }
    private void useDirectOutput() {
        synchronized (recoveryMonitor) {
            if (!accepting || !surface.isValid()) return;
            try {
                // 退让可能与解码器恢复重叠，应切换此刻的解码器和后续恢复使用的目标。
                setRenderTarget(DecoderPlatform.holder(surface, streamWidth, streamHeight));
                MediaCodec codec = MoonlightAccess.codec(this);
                if (codec == null) return;
                codec.setOutputSurface(surface);
                codec.setOnFrameRenderedListener(this::onRendered, callbacks);
            } catch (RuntimeException error) {
                events.failed(-12, "decode", "恢复解码器直出失败：" + error);
            }
        }
    }

    int submitPicture(byte[] bytes, long frame, long pts, int frameType, long receiveUs, long enqueueUs) {
        observeCodec();
        MediaCodec submittedCodec;
        int submittedRecoveries;
        long before;
        synchronized (recoveryMonitor) {
            synchronized (stampsLock) {
                submittedCodec = observedCodec;
                submittedRecoveries = observedRecoveries;
                before = MoonlightAccess.timestamp(this);
                submitting = true;
            }
        }
        int result;
        try {
            // 上游可能等待输出线程执行恢复；调用期间不得持有恢复监视器或回调锁。
            result = super.submitDecodeUnit(bytes, bytes.length, MoonBridge.BUFFER_TYPE_PICDATA,
                    (int) frame, frameType, (char) 0, receiveUs, enqueueUs);
        } finally {
            Stamp completed = null;
            Rendered rendered = null;
            synchronized (recoveryMonitor) {
                synchronized (stampsLock) {
                    submitting = false;
                    long timestamp = MoonlightAccess.timestamp(this);
                    if (timestamp != before && current(submittedCodec, submittedRecoveries)) {
                        Stamp stamp = new Stamp(frame, pts);
                        VideoFrameFeed.stamp(surface, timestamp, frame, pts);
                        rendered = earlyRenders.remove(timestamp);
                        if (rendered != null) completed = stamp;
                        else {
                            // 未呈现票据有界回收，不触发解码重置或伪造完成事件。
                            if (stamps.size() >= 512) stamps.remove(stamps.keySet().iterator().next());
                            stamps.put(timestamp, stamp);
                        }
                    }
                    earlyRenders.clear();
                }
            }
            if (completed != null) observeAndReport(completed, rendered);
        }
        observeCodec();
        return result;
    }

    // 调用者持有 recoveryMonitor → stampsLock；同对象 restart 也必须核恢复计数。
    private boolean current(MediaCodec source, int recoveries) {
        return accepting && source == observedCodec && recoveries == observedRecoveries && surface.isValid()
                && source == MoonlightAccess.codec(this) && recoveries == MoonlightAccess.recoveries(this);
    }
    private void onRendered(MediaCodec source, long timestamp, long ns) {
        Stamp stamp;
        Rendered rendered;
        synchronized (recoveryMonitor) {
            synchronized (stampsLock) {
                if (!accepting || source != observedCodec || !current(source, observedRecoveries)) return;
                stamp = stamps.remove(timestamp);
                if (stamp == null) {
                    if (submitting && earlyRenders.size() < 512)
                        earlyRenders.put(timestamp, new Rendered(source, observedRecoveries, ns));
                    return;
                }
                // 已有首份证明时直接沿原事件路径报告，不再查询格式或分配观察对象。
                if (!output.beginQueryLocked()) { report(stamp, ns); return; }
                rendered = new Rendered(source, observedRecoveries, ns);
            }
        }
        queryAndReport(stamp, rendered);
    }
    private void observeAndReport(Stamp stamp, Rendered rendered) {
        synchronized (recoveryMonitor) {
            synchronized (stampsLock) {
                if (!current(rendered.codec, rendered.recoveries)) return;
                if (!output.beginQueryLocked()) { report(stamp, rendered.ns); return; }
            }
        }
        queryAndReport(stamp, rendered);
    }
    private void queryAndReport(Stamp stamp, Rendered rendered) {
        StreamOutputObservation.Format format = StreamOutputObservation.readFormat(rendered.codec);
        synchronized (recoveryMonitor) {
            synchronized (stampsLock) {
                if (!current(rendered.codec, rendered.recoveries)) return;
                boolean invalid = output.finishQueryLocked(format, stamp.frame, stamp.pts, rendered.ns);
                report(stamp, rendered.ns);
                if (invalid) events.failed(-12, "decode", "MediaCodec 实际输出尺寸或 crop 无效");
            }
        }
    }
    private void report(Stamp stamp, long ns) {
        if (!accepting || !surface.isValid()) return;
        // 上游没有逐帧 dequeue 钩子；真实呈现证明该帧已解码，按原始标识补发事件5。
        events.decoded(stamp.frame, stamp.pts);
        events.presented(stamp.frame, stamp.pts, ns);
    }

    StreamOutputObservation.Snapshot observationSnapshot() {
        synchronized (recoveryMonitor) {
            MediaCodec codec = MoonlightAccess.codec(this);
            int recoveries = MoonlightAccess.recoveries(this);
            synchronized (stampsLock) {
                // 读取不能推进观察状态；尚未接收的新代次立即返回空证明。
                return output.snapshotLocked(serialFor(codec, recoveries), current(codec, recoveries));
            }
        }
    }
    void silence() {
        accepting = false;
        synchronized (stampsLock) { output.clearLocked(); }
    }
    void awaitCallbacks() { synchronized (stampsLock) { stamps.clear(); earlyRenders.clear(); } }
}
