// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.graphics.SurfaceTexture;
import android.view.Surface;
import org.junit.Test;
import static org.junit.Assert.*;

public class VideoFrameFeedDeviceTest {
    @Test public void exactTextureTicketSurvivesSkippedFramesAndRejectsOldDecoder() {
        SurfaceTexture buffer = new SurfaceTexture(false);
        Surface surface = new Surface(buffer);
        try (VideoFrameFeed feed = VideoFrameFeed.watch(surface, surface, () -> {})) {
            VideoFrameFeed.Stream stream = VideoFrameFeed.begin(surface, 160, 96, 60);
            long[] displayed = {0};
            VideoFrameFeed.stamp(surface, 1_000, 7, 117_000);
            VideoFrameFeed.queue(surface, 1_000_001, 1_000, ns -> displayed[0] = ns);
            VideoFrameFeed.stamp(surface, 2_000, 8, 133_000);
            VideoFrameFeed.queue(surface, 2_000_001, 2_000, ns -> displayed[0] = ns);
            VideoFrameFeed.Frame frame = stream.acquire(2_000_001);
            assertTrue(frame.identified);
            assertEquals(8, frame.index);
            assertEquals(133_000, frame.ptsUs);
            assertNull(stream.acquire(1_000_001));
            assertNull(stream.acquire(2_000_001));
            frame.presented(3_000_000);
            assertEquals(3_000_000, displayed[0]);
            long before = stream.revision();
            VideoFrameFeed.queue(surface, 4_000_001, 4_000, ns -> displayed[0] = ns);
            VideoFrameFeed.decoderChanged(surface, done -> done.run());
            assertTrue(stream.revision() > before);
            assertNull(stream.acquire(4_000_001));
            VideoFrameFeed.queue(surface, 5_000_001, 5_000, ns -> displayed[0] = ns);
            assertFalse(stream.acquire(5_000_001).identified);
            VideoFrameFeed.Stream next = VideoFrameFeed.begin(surface, 320, 192, 30);
            stream.stop();
            assertSame(next, feed.current());
            next.stop();
            assertNull(feed.current());
        } finally { surface.release(); buffer.release(); }
    }
}
