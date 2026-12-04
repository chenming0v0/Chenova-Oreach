// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.view.Surface;
import java.util.IdentityHashMap;
import java.util.concurrent.atomic.AtomicReference;

/** 以已登记 Surface 的对象身份单次认领 JNI sink；不把 native 指针暴露给 UI。 */
public final class SessionAudioOutput implements AutoCloseable {
    private static final IdentityHashMap<Surface, SessionAudioOutput> pending = new IdentityHashMap<>();
    private final Surface surface;
    private final Runnable changed;
    private final AtomicReference<AudioOutput> output = new AtomicReference<>();
    private boolean closed;

    private SessionAudioOutput(Surface surface, Runnable changed) {
        this.surface = surface; this.changed = changed;
    }
    public static SessionAudioOutput register(Surface surface, Runnable changed) {
        synchronized (pending) {
            if (pending.containsKey(surface)) throw new IllegalStateException("busy: 音频 Surface 已登记");
            SessionAudioOutput session = new SessionAudioOutput(surface, changed);
            pending.put(surface, session);
            return session;
        }
    }
    static void attach(Surface surface, AudioOutput audio) {
        SessionAudioOutput session;
        synchronized (pending) { session = pending.remove(surface); }
        if (session != null) session.connect(audio);
    }
    private synchronized void connect(AudioOutput audio) {
        if (closed) return;
        output.set(audio);
        audio.observeVolume(new AudioOutput.VolumeListener() {
            // 通知仅唤醒最新状态投影，不在 AudioTrack 锁内重入会话锁或执行停止。
            @Override public void changed() { changed.run(); }
            @Override public void released() { output.compareAndSet(audio, null); changed.run(); }
        });
        changed.run();
    }
    public synchronized int volumePercent() {
        AudioOutput audio = output.get();
        return !closed && audio != null ? audio.volumePercent() : -1;
    }
    public synchronized int setVolume(int percent) {
        AudioOutput audio = output.get();
        if (closed || audio == null) throw new IllegalStateException("unsupported: 本会话没有活动音频");
        return audio.setVolume(percent);
    }
    @Override public synchronized void close() {
        closed = true;
        synchronized (pending) { if (pending.get(surface) == this) pending.remove(surface); }
        AudioOutput audio = output.getAndSet(null);
        if (audio != null) audio.observeVolume(null);
        changed.run();
    }
}
