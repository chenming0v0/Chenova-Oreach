// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Host-side, Android-free framing regression source; deliberately not a hardware capability test. */
public final class EncodedAccessUnitsTest {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static void rejects(Runnable operation) {
        try { operation.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Malformed or uninitialized access unit accepted");
    }
    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }
    private static byte[] annex(byte[]... nals) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] nal : nals) {
            out.write(0); out.write(0); out.write(0); out.write(1); out.write(nal, 0, nal.length);
        }
        return out.toByteArray();
    }
    private static byte[] nal(int type) { return new byte[]{(byte) (type << 1), 1, (byte) 0x80}; }
    public static void main(String[] args) {
        byte[] vps = nal(32), sps = nal(33), pps = nal(34), idr = nal(19), delta = nal(1);
        EncodedAccessUnits hevc = new EncodedAccessUnits("hevc");
        hevc.configuration(annex(vps, sps, pps));
        AvcAccessUnits.Unit key = hevc.normalize(annex(idr), false, false);
        check(key.idr && Arrays.equals(key.bytes, annex(vps, sps, pps, idr)));
        check(!hevc.normalize(annex(delta), false, true).idr); // Actual HEVC NAL type wins over a bad flag.
        check(hevc.normalize(annex(vps, sps, pps), true, false) == null);
        rejects(() -> new EncodedAccessUnits("hevc").normalize(annex(idr), false, true));
        rejects(() -> hevc.normalize(new byte[]{0, 0, 0, 1, 38, 0}, false, true));
        rejects(() -> hevc.normalize(new byte[]{38, 1, (byte) 128}, false, true));

        byte[] hvcc = new byte[23]; hvcc[0] = 1; hvcc[1] = 1; hvcc[21] = 3; hvcc[22] = 3;
        for (byte[] parameter : new byte[][]{vps, sps, pps})
            hvcc = concat(hvcc, new byte[]{(byte) ((parameter[0] >>> 1) & 63), 0, 1, 0, 3}, parameter);
        EncodedAccessUnits lengthHevc = new EncodedAccessUnits("hevc"); lengthHevc.configuration(hvcc);
        check(lengthHevc.normalize(concat(new byte[]{0, 0, 0, 3}, idr), false, true).idr);
        check(lengthHevc.normalize(annex(idr), false, true).idr); // Android Annex B after hvcC CSD.
        byte[] nal256 = new byte[256]; Arrays.fill(nal256, (byte) 0x55); nal256[0] = 2; nal256[1] = 1;
        check(Arrays.equals(lengthHevc.normalize(concat(new byte[]{0, 0, 1, 0}, nal256), false, false).bytes, annex(nal256)));
        rejects(() -> lengthHevc.normalize(new byte[]{0, 0, 0, 10, 38}, false, true));

        byte[] sequence = {0x0a, 1, 0x00}, frame = {0x32, 1, 0x10}, delimiter = {0x12, 0};
        EncodedAccessUnits av1 = new EncodedAccessUnits("av1"); av1.configuration(sequence);
        AvcAccessUnits.Unit av1Key = av1.normalize(frame, false, true);
        check(av1Key.idr && Arrays.equals(av1Key.bytes, concat(sequence, frame)));
        check(Arrays.equals(av1.normalize(concat(delimiter, frame), false, true).bytes, concat(delimiter, sequence, frame)));
        check(Arrays.equals(av1.normalize(concat(sequence, frame), false, true).bytes, concat(sequence, frame)));
        check(!av1.normalize(frame, false, false).idr);
        rejects(() -> new EncodedAccessUnits("av1").normalize(frame, false, true));
        rejects(() -> av1.normalize(new byte[]{0x30, 1, 0x10}, false, true)); // Unsized OBU.
        rejects(() -> av1.normalize(new byte[]{0x32, (byte) 128}, false, true));
        rejects(() -> av1.normalize(new byte[]{0x32, 5, 0x10}, false, true));
        rejects(() -> av1.normalize(concat(frame, delimiter), false, true));
        EncodedAccessUnits av1c = new EncodedAccessUnits("av1");
        av1c.configuration(concat(new byte[]{(byte) 0x81, 0, 0, 0}, sequence));
        check(av1c.normalize(frame, false, true).idr);
        rejects(() -> new EncodedAccessUnits("av1").configuration(concat(new byte[]{(byte) 0x81, 0, 0x40, 0}, sequence)));
        byte[] main10 = hvcc.clone(); main10[17] = 2;
        rejects(() -> new EncodedAccessUnits("hevc").configuration(main10));
        rejects(() -> new EncodedAccessUnits("unknown"));
    }
}
