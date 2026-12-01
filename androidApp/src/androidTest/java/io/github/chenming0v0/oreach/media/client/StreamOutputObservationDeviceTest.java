// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.FrameLayout;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.limelight.binding.video.MediaCodecDecoderRenderer;
import io.github.chenming0v0.oreach.android.MainActivity;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 仅云端：生产 sink ABI/MediaCodec/真实 Surface 输出；不以人工格式单元测试代替。 */
@RunWith(AndroidJUnit4.class)
public class StreamOutputObservationDeviceTest {
    static { NativeBridge.initialize(); System.loadLibrary("oreach_android_media_test"); }
    private static native long nativeOpen(Surface surface);
    private static native void nativeStart(long owner);
    private static native int nativeVideo(long owner, byte[] bytes, long frame, long pts);
    private static native String nativeSnapshot(long owner);
    private static native long[] nativeProbe(long owner);
    private static native void nativeClose(long owner);
    private static final long FRAME = Long.MIN_VALUE + 17, PTS = (1L << 54) + 31;

    private SurfaceView attach(ActivityScenario<MainActivity> scenario) throws Exception {
        AtomicReference<SurfaceView> view = new AtomicReference<>();
        CountDownLatch sized = new CountDownLatch(1);
        scenario.onActivity(activity -> {
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            SurfaceView surface = new SurfaceView(activity);
            surface.getHolder().setFixedSize(640, 360);
            surface.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override public void surfaceCreated(SurfaceHolder holder) {}
                @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                    if (holder.getSurface().isValid() && width == 640 && height == 360) sized.countDown();
                }
                @Override public void surfaceDestroyed(SurfaceHolder holder) { NativeBridge.detachSurface(holder.getSurface()); }
            });
            FrameLayout root = new FrameLayout(activity); root.addView(surface);
            activity.setContentView(root); view.set(surface);
        });
        assertTrue("真实 Surface 就绪超时", sized.await(10, TimeUnit.SECONDS));
        return view.get();
    }
    private List<byte[]> packets() throws Exception {
        List<byte[]> packets = new ArrayList<>();
        try (DataInputStream input = new DataInputStream(InstrumentationRegistry.getInstrumentation()
                .getContext().getAssets().open("android-media/video.au"))) {
            int first;
            while ((first = input.read()) >= 0) {
                int length = (first << 24) | (input.readUnsignedByte() << 16) | (input.readUnsignedByte() << 8) | input.readUnsignedByte();
                assertTrue(length > 0 && length <= 16 * 1024 * 1024);
                byte[] packet = new byte[length]; input.readFully(packet); packets.add(packet);
            }
        }
        assertTrue("需要完整生产 H264 夹具", packets.size() >= 90);
        return packets;
    }
    private void save(String name, String json) throws Exception {
        File root = new File(InstrumentationRegistry.getInstrumentation().getTargetContext().getExternalFilesDir(null), "media-evidence");
        assertTrue(root.isDirectory() || root.mkdirs());
        try (FileOutputStream stream = new FileOutputStream(new File(root, name))) {
            stream.write(json.getBytes(StandardCharsets.UTF_8));
        }
    }
    private String awaitObservation(Callable<String> read) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 10000;
        String raw = read.call();
        while (new JSONObject(raw).isNull("decoder") && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(20); raw = read.call();
        }
        if (new JSONObject(raw).isNull("decoder")) save("output-observation-timeout.json", raw);
        assertFalse("真实输出观察超时：" + raw, new JSONObject(raw).isNull("decoder"));
        return raw;
    }
    private JSONObject verifyOutput(String raw, long baseFrame, long basePts) throws Exception {
        JSONObject json = new JSONObject(raw), decoder = json.getJSONObject("decoder"), first = json.getJSONObject("first_presented");
        assertEquals(2, json.getInt("schema_version"));
        assertEquals("mediacodec_output_format", decoder.getString("source"));
        assertEquals(1280, decoder.getInt("visible_width")); assertEquals(720, decoder.getInt("visible_height"));
        assertTrue(decoder.getInt("coded_width") >= 1280); assertTrue(decoder.getInt("coded_height") >= 720);
        assertFalse(decoder.getString("implementation").isEmpty());
        // Android JSONObject 会把超过 signed long 的数读成 double；按原始十进制验证全部64位。
        Matcher frames = Pattern.compile("\"frame_index\":([0-9]+)").matcher(raw);
        assertTrue(frames.find()); String frame = frames.group(1);
        assertTrue(frames.find()); assertEquals(frame, frames.group(1)); assertFalse(frames.find());
        long index = new BigInteger(frame).subtract(new BigInteger(Long.toUnsignedString(baseFrame))).longValueExact();
        assertTrue(index >= 0 && index < 90);
        assertEquals(basePts + index * 33333, decoder.getLong("pts_us"));
        assertEquals(decoder.getLong("pts_us"), first.getLong("pts_us"));
        assertTrue(first.getLong("monotonic_us") > 0);
        return json;
    }
    @Test public void nativeGetterTracksRealOutputAndRejectsDestroyedOwner() throws Exception {
        List<byte[]> packets = packets();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            long previousOwner = 0;
            for (int pass = 0; pass < 2; pass++) {
                SurfaceView view = attach(scenario);
                Surface surface = view.getHolder().getSurface();
                long owner = nativeOpen(surface);
                assertTrue(owner != 0 && owner != previousOwner);
                boolean closed = false;
                try {
                    String pending = nativeSnapshot(owner);
                    assertTrue(new JSONObject(pending).isNull("decoder"));
                    assertTrue(new JSONObject(pending).isNull("first_presented"));
                    assertEquals(pending, nativeSnapshot(owner));
                    assertArrayEquals(new long[]{-1, pending.getBytes(StandardCharsets.UTF_8).length, 0, 0, 0}, nativeProbe(owner));
                    assertTrue(pending.contains("\"media_id\":9223372036854775825"));
                    assertEquals((1L << 54) + 31, new JSONObject(pending).getJSONObject("native_context").getLong("wire_media_id"));
                    nativeStart(owner);
                    assertTrue("setup/start不能制造首帧", new JSONObject(nativeSnapshot(owner)).isNull("decoder"));
                    for (int i = 0; i < 60; i++) {
                        int rc = nativeVideo(owner, packets.get(i), FRAME + i, PTS + i * 33333);
                        assertTrue("submit=" + rc, rc == 0 || rc == 1); SystemClock.sleep(34);
                    }
                    String raw = awaitObservation(() -> nativeSnapshot(owner));
                    JSONObject observed = verifyOutput(raw, FRAME, PTS);
                    assertEquals(owner, observed.getLong("owner"));
                    assertEquals(1, observed.getLong("decoder_serial"));
                    assertEquals(raw, nativeSnapshot(owner));
                    long[] probe = nativeProbe(owner);
                    assertTrue(probe[2] > 0 && probe[3] > 0); assertEquals(0, probe[4]);
                    save("output-observation-native-" + pass + ".json", raw);
                    scenario.recreate();
                    assertTrue("Surface销毁后清除证明", new JSONObject(nativeSnapshot(owner)).isNull("decoder"));
                    nativeClose(owner); closed = true;
                    assertArrayEquals(new long[]{-7, 0, 0, 0, 0}, nativeProbe(owner));
                    previousOwner = owner;
                } finally { if (!closed) nativeClose(owner); }
            }
        }
    }

    private static final class Capture implements DecoderEvents {
        volatile StreamOutputObservation observation;
        final AtomicInteger decoded = new AtomicInteger(), presented = new AtomicInteger();
        final AtomicReference<String> error = new AtomicReference<>();
        @Override public void observing(StreamOutputObservation observation) { this.observation = observation; }
        @Override public void decoded(long frame, long pts) { decoded.incrementAndGet(); }
        @Override public void presented(long frame, long pts, long ns) { presented.incrementAndGet(); }
        @Override public void played(long frames, long ns) {}
        @Override public void needIdr() {}
        @Override public void surfaceLost() {}
        @Override public void failed(int status, String stage, String detail) { error.set(detail); }
        String snapshot() { return observation.snapshot().json(1, 2, 3, 4); }
    }
    private void feed(MoonlightDecoder decoder, List<byte[]> packets, long frame, long pts) {
        for (int i = 0; i < 60; i++) {
            int rc = decoder.submit(ByteBuffer.wrap(packets.get(i)), frame + i, pts + i * 33333);
            assertTrue("submit=" + rc + " " + decoder.lastError(), rc == 0 || rc == 1); SystemClock.sleep(34);
        }
    }
    @Test public void actualCodecRestartRequiresNewPresentedProof() throws Exception {
        List<byte[]> packets = packets();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            SurfaceView view = attach(scenario);
            Capture capture = new Capture();
            MoonlightDecoder decoder = new MoonlightDecoder(view.getHolder().getSurface(), capture);
            try {
                assertEquals(0, decoder.setup(1280, 720, 30, 1, "")); assertEquals(0, decoder.start());
                feed(decoder, packets, FRAME, PTS);
                String before = awaitObservation(capture::snapshot); verifyOutput(before, FRAME, PTS);
                Field rendererField = MoonlightDecoder.class.getDeclaredField("renderer"); rendererField.setAccessible(true);
                MoonlightRenderer renderer = (MoonlightRenderer) rendererField.get(decoder);
                int recoveries = MoonlightAccess.recoveries(renderer);
                Field typeField = MediaCodecDecoderRenderer.class.getDeclaredField("codecRecoveryType"); typeField.setAccessible(true);
                Field restartField = MediaCodecDecoderRenderer.class.getDeclaredField("CR_RECOVERY_TYPE_RESTART"); restartField.setAccessible(true);
                // 仅注入恢复请求；实际 stop/configure/start 由生产上游线程执行。
                synchronized (MoonlightAccess.recoveryMonitor(renderer)) {
                    assertTrue(((AtomicInteger) typeField.get(renderer)).compareAndSet(0, restartField.getInt(null)));
                }
                int rc = decoder.submit(ByteBuffer.wrap(packets.get(61)), FRAME + 61, PTS + 61 * 33333);
                assertTrue(rc == 0 || rc == 1);
                assertTrue("必须发生真实codec恢复", MoonlightAccess.recoveries(renderer) > recoveries);
                JSONObject pending = new JSONObject(capture.snapshot());
                assertTrue(pending.getLong("decoder_serial") > new JSONObject(before).getLong("decoder_serial"));
                assertTrue(pending.isNull("decoder")); assertTrue(pending.isNull("first_presented"));
                save("output-observation-recovery-pending.json", pending.toString());
                feed(decoder, packets, FRAME + 1000, PTS + 10_000_000);
                String after = awaitObservation(capture::snapshot);
                JSONObject observed = verifyOutput(after, FRAME + 1000, PTS + 10_000_000);
                assertEquals(pending.getLong("decoder_serial"), observed.getLong("decoder_serial"));
                assertTrue(capture.decoded.get() > 0 && capture.presented.get() > 0); assertNull(capture.error.get());
                save("output-observation-recovery-presented.json", after);
                decoder.stop();
                assertTrue(new JSONObject(capture.snapshot()).isNull("decoder"));
            } finally { assertEquals(decoder.lastError(), 0, decoder.cleanup()); }
        }
    }
}
