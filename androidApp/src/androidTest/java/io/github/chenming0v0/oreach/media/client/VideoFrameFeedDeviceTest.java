// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.graphics.SurfaceTexture;
import android.view.Surface;
import org.junit.Test;
import static org.junit.Assert.*;

public class VideoFrameFeedDeviceTest {
    @Test public void lateCodecClockPreservesCurrentSampleAndStopBelongsToItsStream() {
        SurfaceTexture buffer = new SurfaceTexture(false);
        Surface surface = new Surface(buffer);
        try (VideoFrameFeed feed = VideoFrameFeed.watch(surface, () -> {}, () -> {})) {
            VideoFrameFeed.Stream stream = VideoFrameFeed.begin(surface, 160, 96, 60);
            stream.submitting();
            stream.accepted(7, 117_000);
            VideoFrameFeed.Frame fresh = stream.latest();
            assertEquals(7, fresh.index);
            assertTrue(fresh.sampleAfterNs > fresh.timeNs);
            stream.presented(7, 117_000, System.nanoTime() - 25_000_000_000L);
            assertSame(fresh, stream.latest());
            stream.presented(7, 117_000, System.nanoTime());
            assertNotSame(fresh, stream.latest());
            assertEquals(stream.latest().sampleAfterNs, stream.latest().timeNs);
            VideoFrameFeed.Stream next = VideoFrameFeed.begin(surface, 320, 192, 30);
            stream.stop();
            assertSame(next, feed.current());
            assertNull(next.latest());
            next.stop();
            assertNull(feed.current());
        } finally {
            surface.release();
            buffer.release();
        }
    }
}
