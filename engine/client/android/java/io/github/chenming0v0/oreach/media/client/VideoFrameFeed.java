// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.view.Surface;
import java.util.IdentityHashMap;

/** 让绘制在视频上方的视图订阅当前 Surface 的真实呈现时钟。 */
public final class VideoFrameFeed implements AutoCloseable {
    private static final IdentityHashMap<Surface, VideoFrameFeed> bindings = new IdentityHashMap<>();
    private final Surface surface;
    private final Runnable changed, invalidatePrediction;
    private volatile Stream stream;

    private VideoFrameFeed(Surface surface, Runnable changed, Runnable invalidatePrediction) {
        this.surface = surface;
        this.changed = changed;
        this.invalidatePrediction = invalidatePrediction;
    }

    public static VideoFrameFeed watch(Surface surface, Runnable changed, Runnable invalidatePrediction) {
        VideoFrameFeed feed = new VideoFrameFeed(surface, changed, invalidatePrediction);
        synchronized (bindings) { bindings.put(surface, feed); }
        return feed;
    }

    public Stream current() { return stream; }

    static Stream begin(Surface surface, int width, int height, int fps) {
        synchronized (bindings) {
            VideoFrameFeed feed = bindings.get(surface);
            if (feed == null) return null;
            Stream next = new Stream(feed, width, height, fps);
            feed.stream = next;
            feed.changed.run();
            return next;
        }
    }

    @Override public void close() {
        synchronized (bindings) {
            if (bindings.get(surface) == this) bindings.remove(surface);
            stream = null;
        }
    }

    public static final class Frame {
        public final long index, ptsUs, timeNs, sampleAfterNs;
        private Frame(long index, long ptsUs, long timeNs, long sampleAfterNs) {
            this.index = index;
            this.ptsUs = ptsUs;
            this.timeNs = timeNs;
            this.sampleAfterNs = sampleAfterNs;
        }
    }

    public static final class Stream {
        private final VideoFrameFeed feed;
        public final int width, height, fps;
        private volatile Frame rendered, fallback;
        private final long batchThresholdNs, decodeGraceNs;
        private volatile long submittedNs;
        private Stream(VideoFrameFeed feed, int width, int height, int fps) {
            this.feed = feed;
            this.width = width;
            this.height = height;
            this.fps = fps;
            batchThresholdNs = Math.max(32_000_000L, 2_000_000_000L / fps);
            decodeGraceNs = Math.min(10_000_000L, 500_000_000L / fps);
        }
        public Frame latest() {
            Frame shown = rendered, accepted = fallback;
            return accepted != null && (shown == null || accepted.index > shown.index) ? accepted : shown;
        }
        public long submittedNs() { return submittedNs; }
        void submitting() {
            submittedNs = System.nanoTime();
            feed.invalidatePrediction.run();
        }
        // 呈现通知可能从首帧起就延迟。用完整 AU 唤醒采样，图像始终由显示 Surface 提供。
        void accepted(long index, long ptsUs) {
            Frame shown = rendered;
            long now = System.nanoTime();
            if (feed.stream == this && (shown == null || (index > shown.index && now - shown.timeNs > batchThresholdNs))) {
                fallback = new Frame(index, ptsUs, now, now + decodeGraceNs);
                feed.changed.run();
            }
        }
        void presented(long index, long ptsUs, long shownNs) {
            // 历史呈现通知仍由媒体统计记录，不能替换采样层正在使用的新鲜提交时钟。
            long age = System.nanoTime() - shownNs;
            Frame before = rendered;
            if (feed.stream != this || age < 0 || age > batchThresholdNs ||
                    (before != null && shownNs <= before.timeNs)) return;
            rendered = new Frame(index, ptsUs, shownNs, shownNs);
            feed.changed.run();
        }
        void stop() {
            synchronized (bindings) {
                if (feed.stream != this) return;
                feed.stream = null;
                feed.changed.run();
            }
        }
    }
}
