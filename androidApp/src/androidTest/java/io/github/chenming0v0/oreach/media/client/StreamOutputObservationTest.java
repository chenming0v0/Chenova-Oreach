// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import android.media.MediaFormat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** 云端 Android 单元测试：人工 MediaFormat 仅验证生产转换规则，设备输出另测。 */
@RunWith(AndroidJUnit4.class)
public class StreamOutputObservationTest {
    private MediaFormat cropped() {
        MediaFormat value = MediaFormat.createVideoFormat("video/avc", 1920, 1088);
        value.setInteger("crop-left", 2); value.setInteger("crop-right", 1917);
        value.setInteger("crop-top", 4); value.setInteger("crop-bottom", 1083);
        return value;
    }
    @Test public void inclusiveCropUsesOutputBufferDimensions() {
        StreamOutputObservation.Format result = StreamOutputObservation.fromFormat(cropped(), "test.decoder");
        assertNotNull(result); assertFalse(result.invalid);
        assertEquals(1920, result.codedWidth); assertEquals(1088, result.codedHeight);
        assertEquals(1916, result.visibleWidth); assertEquals(1080, result.visibleHeight);
        result = StreamOutputObservation.fromFormat(MediaFormat.createVideoFormat("video/avc", 1280, 720), "test.decoder");
        assertEquals(1280, result.visibleWidth); assertEquals(720, result.visibleHeight);
    }
    @Test public void missingFieldsAndPartialCropRemainPending() {
        MediaFormat value = new MediaFormat();
        assertNull(StreamOutputObservation.fromFormat(value, "test.decoder"));
        value.setInteger(MediaFormat.KEY_WIDTH, 1920);
        assertNull(StreamOutputObservation.fromFormat(value, "test.decoder"));
        value.setInteger(MediaFormat.KEY_HEIGHT, 1088);
        value.setInteger("crop-left", 0);
        assertNull(StreamOutputObservation.fromFormat(value, "test.decoder"));
        value = cropped(); value.setString(MediaFormat.KEY_WIDTH, "1920");
        assertNull(StreamOutputObservation.fromFormat(value, "test.decoder"));
    }
    @Test public void invalidCropAndNonpositiveDimensionsAreRejected() {
        String[] keys = {"crop-left", "crop-right", "crop-top", "crop-bottom", MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT};
        int[] values = {-1, 1920, -1, 1088, 0, -1};
        for (int i = 0; i < keys.length; i++) {
            MediaFormat value = cropped(); value.setInteger(keys[i], values[i]);
            assertTrue(keys[i], StreamOutputObservation.fromFormat(value, "test.decoder").invalid);
        }
        MediaFormat reversed = cropped(); reversed.setInteger("crop-right", 1);
        assertTrue(StreamOutputObservation.fromFormat(reversed, "test.decoder").invalid);
    }
    @Test public void jsonPreservesUnsignedIdentityAndPairedFrame() throws Exception {
        StreamOutputObservation.Format format = StreamOutputObservation.fromFormat(cropped(), "decoder\"quoted");
        long frame = Long.MIN_VALUE + 17, pts = (1L << 54) + 31;
        String raw = new StreamOutputObservation.Snapshot(9, format, frame, pts, 123456)
                .json(-1L, Long.MIN_VALUE, (1L << 54) + 7, 3);
        assertTrue(raw.contains("\"owner\":18446744073709551615"));
        assertTrue(raw.contains("\"media_id\":9223372036854775808"));
        assertEquals(2, raw.split("\"frame_index\":9223372036854775825", -1).length - 1);
        JSONObject json = new JSONObject(raw);
        assertEquals(6, json.length());
        assertEquals(2, json.getInt("schema_version"));
        assertEquals("mediacodec_output_format", json.getJSONObject("decoder").getString("source"));
        assertEquals("decoder\"quoted", json.getJSONObject("decoder").getString("implementation"));
        assertEquals(pts, json.getJSONObject("decoder").getLong("pts_us"));
        assertEquals(pts, json.getJSONObject("first_presented").getLong("pts_us"));
        assertEquals(123456, json.getJSONObject("first_presented").getLong("monotonic_us"));
    }
    @Test public void firstProofIsStableAndRecoveryClearsBothParts() throws Exception {
        StreamOutputObservation output = new StreamOutputObservation(null);
        assertTrue(output.beginQueryLocked());
        assertFalse(output.beginQueryLocked());
        StreamOutputObservation.Format format = StreamOutputObservation.fromFormat(cropped(), "test.decoder");
        assertFalse(output.finishQueryLocked(format, 31, 47, 99000));
        assertFalse(output.beginQueryLocked());
        String first = output.snapshotLocked(1, true).json(3, 4, 5, 6);
        output.finishQueryLocked(format, 32, 48, 100000);
        assertEquals(first, output.snapshotLocked(1, true).json(3, 4, 5, 6));
        assertTrue(new JSONObject(output.snapshotLocked(1, false).json(3, 4, 5, 6)).isNull("decoder"));
        output.clearLocked();
        JSONObject pending = new JSONObject(output.snapshotLocked(2, true).json(3, 4, 5, 6));
        assertEquals(2, pending.getLong("decoder_serial"));
        assertTrue(pending.isNull("decoder")); assertTrue(pending.isNull("first_presented"));
        assertTrue(output.beginQueryLocked());
    }
}
