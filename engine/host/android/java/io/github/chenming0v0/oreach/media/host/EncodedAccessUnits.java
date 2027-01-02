// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Normalizes only encoder output framing. It never changes the encoded codec. */
final class EncodedAccessUnits {
    private final String codec;
    private final AvcAccessUnits avc;
    private int lengthBytes;
    private byte[] vps, sps, pps, sequence;

    EncodedAccessUnits(String codec) {
        if (!"h264".equals(codec) && !"hevc".equals(codec) && !"av1".equals(codec))
            throw new IllegalArgumentException("Unknown video codec: " + codec);
        this.codec = codec;
        this.avc = "h264".equals(codec) ? new AvcAccessUnits() : null;
    }

    void configuration(byte[] bytes) { normalize(bytes, true, false); }

    AvcAccessUnits.Unit normalize(byte[] bytes, boolean config, boolean keyFrame) {
        if (avc != null) return avc.normalize(bytes, config);
        if ("av1".equals(codec)) return av1(bytes, config, keyFrame);
        boolean randomAccess = false, frame = false;
        List<byte[]> nals = hevcNals(bytes, config);
        for (byte[] nal : nals) {
            if (nal.length < 2 || (nal[0] & 128) != 0 || (nal[1] & 7) == 0)
                throw new IllegalArgumentException("Invalid HEVC NAL header");
            int type = (nal[0] >>> 1) & 63;
            if (type == 32) vps = nal.clone();
            if (type == 33) sps = nal.clone();
            if (type == 34) pps = nal.clone();
            frame |= type <= 31;
            // BLA/IDR/CRA are HEVC IRAP pictures, not AVC type-5 NALs.
            randomAccess |= type >= 16 && type <= 21;
        }
        if (!frame) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (randomAccess) {
            if (vps == null || sps == null || pps == null)
                throw new IllegalArgumentException("HEVC random access has no VPS/SPS/PPS");
            appendNal(out, vps); appendNal(out, sps); appendNal(out, pps);
        }
        for (byte[] nal : nals) {
            int type = (nal[0] >>> 1) & 63;
            if (type < 32 || type > 34) appendNal(out, nal);
        }
        return new AvcAccessUnits.Unit(out.toByteArray(), randomAccess);
    }

    private List<byte[]> hevcNals(byte[] bytes, boolean config) {
        List<byte[]> result = new ArrayList<>();
        if (config && bytes.length >= 23 && bytes[0] == 1) {
            // HEVCDecoderConfigurationRecord (hvcC), including every array.
            if ((bytes[1] & 31) != 1 || (bytes[17] & 7) != 0 || (bytes[18] & 7) != 0)
                throw new IllegalArgumentException("HEVC output is not Main 8-bit");
            lengthBytes = (bytes[21] & 3) + 1;
            int p = 23, arrays = bytes[22] & 255;
            for (int i = 0; i < arrays; i++) {
                if (p + 3 > bytes.length) throw new IllegalArgumentException("Truncated hvcC array");
                p++;
                int count = be16(bytes, p); p += 2;
                for (int n = 0; n < count; n++) {
                    int size = be16(bytes, p); p += 2;
                    if (size < 2 || size > bytes.length - p) throw new IllegalArgumentException("Invalid hvcC NAL");
                    result.add(Arrays.copyOfRange(bytes, p, p + size)); p += size;
                }
            }
            if (p != bytes.length) throw new IllegalArgumentException("Trailing hvcC bytes");
            return result;
        }
        // Prefer a complete, valid length-prefixed sample when hvcC declared its length size.
        // A valid NAL length such as 0x00000100 must not be mistaken for a start code.
        if (lengthBytes != 0) {
            try {
                for (int p = 0; p < bytes.length;) {
                    if (p + lengthBytes > bytes.length) throw new IllegalArgumentException("Truncated HEVC NAL length");
                    long size = 0;
                    for (int n = 0; n < lengthBytes; n++) size = (size << 8) | (bytes[p++] & 255);
                    if (size < 2 || size > bytes.length - p || (bytes[p] & 128) != 0 || (bytes[p + 1] & 7) == 0)
                        throw new IllegalArgumentException("Invalid HEVC NAL length/header");
                    result.add(Arrays.copyOfRange(bytes, p, p + (int) size)); p += (int) size;
                }
                return result;
            } catch (IllegalArgumentException invalidLength) {
                if (prefix(bytes, 0) == 0) throw invalidLength;
                result.clear();
            }
        }
        // Android may emit Annex B even when CSD used a configuration record.
        if (prefix(bytes, 0) != 0) {
            int p = 0;
            while (p < bytes.length) {
                int code = prefix(bytes, p);
                if (code == 0) throw new IllegalArgumentException("Invalid HEVC Annex B prefix");
                int begin = p + code, end = begin;
                while (end < bytes.length && prefix(bytes, end) == 0) end++;
                int nalEnd = end;
                while (nalEnd > begin && bytes[nalEnd - 1] == 0) nalEnd--;
                if (nalEnd > begin) result.add(Arrays.copyOfRange(bytes, begin, nalEnd));
                p = end;
            }
            return result;
        }

        if (config && bytes.length >= 2) {
            int type = (bytes[0] >>> 1) & 63;
            if (type >= 32 && type <= 34) { result.add(bytes); return result; }
        }
        throw new IllegalArgumentException("Unknown HEVC output framing");
    }

    private AvcAccessUnits.Unit av1(byte[] bytes, boolean config, boolean keyFrame) {
        // av1C has four fixed bytes preceding the low-overhead configOBUs.
        int p = config && bytes.length >= 4 && (bytes[0] & 255) == 0x81 ? 4 : 0;
        if (p == 4 && ((bytes[1] & 0xe0) != 0 || (bytes[2] & 0x60) != 0))
            throw new IllegalArgumentException("AV1 output is not Main 8-bit");
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        int temporalDelimiterEnd = 0;
        boolean containsFrame = false, containsSequence = false;
        while (p < bytes.length) {
            int begin = p, header = bytes[p++] & 255, type = (header >>> 3) & 15;
            if ((header & 129) != 0 || type == 0 || (header & 2) == 0)
                throw new IllegalArgumentException("AV1 output must contain sized low-overhead OBUs");
            if ((header & 4) != 0) {
                if (p >= bytes.length || (bytes[p++] & 7) != 0)
                    throw new IllegalArgumentException("Invalid AV1 OBU extension");
            }
            long size = 0; int shift = 0, count = 0, value;
            do {
                if (p >= bytes.length || ++count > 8) throw new IllegalArgumentException("Invalid AV1 OBU size");
                value = bytes[p++] & 255; size |= (long) (value & 127) << shift; shift += 7;
            } while ((value & 128) != 0);
            if (size > bytes.length - p) throw new IllegalArgumentException("Truncated AV1 OBU");
            p += (int) size;
            if (type == 2) {
                if (frame.size() != 0) throw new IllegalArgumentException("Multiple AV1 temporal units in one access unit");
                temporalDelimiterEnd = p - begin;
            }
            if (type == 1) { sequence = Arrays.copyOfRange(bytes, begin, p); containsSequence = true; }
            containsFrame |= type == 3 || type == 6; // FRAME_HEADER or FRAME
            frame.write(bytes, begin, p - begin);
        }
        if (!containsFrame) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] payload = frame.toByteArray();
        // Keep a temporal delimiter first when prepending a cached sequence header.
        out.write(payload, 0, temporalDelimiterEnd);
        if (keyFrame && !containsSequence) {
            if (sequence == null) throw new IllegalArgumentException("AV1 key frame has no sequence header");
            out.write(sequence, 0, sequence.length);
        }
        out.write(payload, temporalDelimiterEnd, payload.length - temporalDelimiterEnd);
        return new AvcAccessUnits.Unit(out.toByteArray(), keyFrame);
    }

    private static int prefix(byte[] bytes, int p) {
        if (p + 3 <= bytes.length && bytes[p] == 0 && bytes[p + 1] == 0) {
            if (bytes[p + 2] == 1) return 3;
            if (p + 4 <= bytes.length && bytes[p + 2] == 0 && bytes[p + 3] == 1) return 4;
        }
        return 0;
    }
    private static int be16(byte[] bytes, int p) {
        if (p + 2 > bytes.length) throw new IllegalArgumentException("Truncated HEVC configuration");
        return ((bytes[p] & 255) << 8) | (bytes[p + 1] & 255);
    }
    private static void appendNal(ByteArrayOutputStream out, byte[] nal) {
        out.write(0); out.write(0); out.write(0); out.write(1); out.write(nal, 0, nal.length);
    }
}
