// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.view.Surface;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.function.LongConsumer;
import java.util.function.Consumer;

/** 把解码纹理的时间戳、远端帧票据和显示回执绑定；生成帧不进入真帧统计。 */
public final class VideoFrameFeed implements AutoCloseable {
    private static final IdentityHashMap<Surface, VideoFrameFeed> bindings = new IdentityHashMap<>();
    private final Surface surface, textureSurface;
    private final Runnable changed;
    private volatile Stream stream;
    private volatile boolean direct;
    private Consumer<Runnable> fallback;

    private VideoFrameFeed(Surface surface, Surface textureSurface, Runnable changed) {
        this.surface = surface; this.textureSurface = textureSurface; this.changed = changed;
    }
    public static VideoFrameFeed watch(Surface surface, Surface textureSurface, Runnable changed) {
        VideoFrameFeed feed = new VideoFrameFeed(surface, textureSurface, changed);
        synchronized (bindings) { bindings.put(surface, feed); }
        return feed;
    }
    private static VideoFrameFeed lookup(Surface surface) {
        synchronized (bindings) { return bindings.get(surface); }
    }
    static Surface decoderSurface(Surface surface) {
        VideoFrameFeed feed = lookup(surface);
        return feed == null || feed.direct ? surface : feed.textureSurface;
    }
    static boolean textureTarget(Surface surface) { return decoderSurface(surface) != surface; }
    public Stream current() { return stream; }
    static Stream begin(Surface surface, int width, int height, int fps) {
        VideoFrameFeed feed = lookup(surface);
        if (feed == null) return null;
        Stream next;
        synchronized (feed) {
            if (feed.direct) return null;
            next = new Stream(feed, width, height, fps);
            feed.stream = next;
        }
        feed.changed.run();
        return next;
    }
    static void stamp(Surface surface, long codecPtsUs, long index, long ptsUs) {
        VideoFrameFeed feed = lookup(surface);
        Stream current = feed == null ? null : feed.stream;
        if (current != null) current.stamp(codecPtsUs, index, ptsUs);
    }
    static void decoderChanged(Surface surface, Consumer<Runnable> fallback) {
        VideoFrameFeed feed = lookup(surface);
        if (feed == null) return;
        synchronized (feed) { feed.fallback = fallback; }
        Stream current = feed.stream;
        if (current != null) current.reset();
    }
    static boolean queue(Surface surface, long textureNs, long codecPtsUs, LongConsumer displayed) {
        VideoFrameFeed feed = lookup(surface);
        Stream current = feed == null || feed.direct ? null : feed.stream;
        if (current == null) return false;
        current.queue(textureNs, codecPtsUs, displayed);
        return true;
    }
    /** EGL 必须先断开显示 Surface，再让解码器接回直出。 */
    public void useDirectOutput(Runnable detached) {
        Consumer<Runnable> action;
        synchronized (this) { direct = true; action = fallback; }
        Stream before = stream;
        stream = null;
        if (before != null) before.reset();
        if (action != null) action.accept(detached); else detached.run();
    }
    @Override public void close() {
        synchronized (bindings) {
            if (bindings.get(surface) == this) bindings.remove(surface);
        }
        Stream before = stream;
        stream = null;
        if (before != null) before.reset();
    }

    public static final class Frame {
        public final long index, ptsUs, revision;
        public final boolean identified;
        private final LongConsumer displayed;
        private Frame(Stamp stamp, long revision, LongConsumer displayed) {
            index = stamp == null ? -1 : stamp.index;
            ptsUs = stamp == null ? 0 : stamp.ptsUs;
            identified = stamp != null;
            this.revision = revision; this.displayed = displayed;
        }
        public void presented(long ns) { displayed.accept(ns); }
    }
    private static final class Stamp {
        final long index, ptsUs;
        Stamp(long index, long ptsUs) { this.index = index; this.ptsUs = ptsUs; }
    }
    private static final class Ticket {
        final long codecPtsUs;
        final LongConsumer displayed;
        Ticket(long codecPtsUs, LongConsumer displayed) { this.codecPtsUs = codecPtsUs; this.displayed = displayed; }
    }
    public static final class Stream {
        private final VideoFrameFeed feed;
        public final int width, height, fps;
        private final LinkedHashMap<Long, Stamp> stamps = new LinkedHashMap<>();
        private final LinkedHashMap<Long, Ticket> tickets = new LinkedHashMap<>();
        private long revision;
        private Stream(VideoFrameFeed feed, int width, int height, int fps) {
            this.feed = feed; this.width = width; this.height = height; this.fps = fps;
        }
        private synchronized void stamp(long codecPtsUs, long index, long ptsUs) {
            if (stamps.size() >= 128) stamps.remove(stamps.keySet().iterator().next());
            stamps.put(codecPtsUs, new Stamp(index, ptsUs));
        }
        private synchronized void queue(long textureNs, long codecPtsUs, LongConsumer displayed) {
            if (tickets.size() >= 32) tickets.remove(tickets.keySet().iterator().next());
            tickets.put(textureNs, new Ticket(codecPtsUs, displayed));
        }
        /** updateTexImage 可以跳过旧帧；只认当前纹理的精确票据，绝不借用最新提交的 PTS。 */
        public synchronized Frame acquire(long textureNs) {
            Ticket ticket = tickets.get(textureNs);
            tickets.entrySet().removeIf(entry -> entry.getKey() <= textureNs);
            if (ticket == null) return null;
            Stamp stamp = stamps.get(ticket.codecPtsUs);
            stamps.entrySet().removeIf(entry -> entry.getKey() <= ticket.codecPtsUs);
            return new Frame(stamp, revision, ticket.displayed);
        }
        public synchronized long revision() { return revision; }
        private void reset() {
            synchronized (this) { stamps.clear(); tickets.clear(); revision++; }
            feed.changed.run();
        }
        void stop() {
            synchronized (feed) {
                if (feed.stream != this) return;
                feed.stream = null;
            }
            reset();
        }
    }
}
