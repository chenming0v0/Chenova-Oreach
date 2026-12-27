// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import org.junit.Test;
import static org.junit.Assert.*;

/** Surface 只作为注册表键；用空键在 JVM 上执行生产票据逻辑，不调用 Android 方法。 */
public class VideoFrameTicketsTest {
    @Test public void skippedAndDuplicateTexturesCannotBorrowAnotherFramesPts() {
        try (VideoFrameFeed feed = VideoFrameFeed.watch(null, null, () -> {})) {
            VideoFrameFeed.Stream stream = VideoFrameFeed.begin(null, 1920, 1080, 60);
            VideoFrameFeed.stamp(null, 100, 7, 117000);
            VideoFrameFeed.queue(null, 1000, 100, ns -> {});
            VideoFrameFeed.stamp(null, 200, 8, 133000);
            VideoFrameFeed.queue(null, 2000, 200, ns -> {});
            VideoFrameFeed.Frame frame = stream.acquire(2000);
            assertTrue(frame.identified);
            assertEquals(8, frame.index);
            assertEquals(133000, frame.ptsUs);
            assertNull(stream.acquire(1000));
            assertNull(stream.acquire(2000));
            VideoFrameFeed.queue(null, 3000, 300, ns -> {});
            assertFalse(stream.acquire(3000).identified);
        }
    }
    @Test public void recoveryAndOldSessionStopCannotClaimFreshFrames() {
        try (VideoFrameFeed feed = VideoFrameFeed.watch(null, null, () -> {})) {
            VideoFrameFeed.Stream first = VideoFrameFeed.begin(null, 1920, 1080, 60);
            VideoFrameFeed.stamp(null, 100, 7, 117000);
            VideoFrameFeed.queue(null, 1000, 100, ns -> {});
            long revision = first.revision();
            VideoFrameFeed.decoderChanged(null, Runnable::run);
            assertTrue(first.revision() > revision);
            assertNull(first.acquire(1000));
            VideoFrameFeed.Stream second = VideoFrameFeed.begin(null, 1280, 720, 30);
            first.stop();
            assertSame(second, feed.current());
            int[] detached = {0};
            feed.useDirectOutput(() -> detached[0]++);
            assertEquals(1, detached[0]);
            assertNull(feed.current());
            assertFalse(VideoFrameFeed.queue(null, 2000, 200, ns -> {}));
        }
    }
}
