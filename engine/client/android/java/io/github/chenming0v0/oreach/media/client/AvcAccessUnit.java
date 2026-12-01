// SPDX-License-Identifier: GPL-3.0-only
// SPS/VUI 处理依据 Moonlight Android；保留真实参考帧数，见 SOURCES.md。
package io.github.chenming0v0.oreach.media.client;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

final class AvcAccessUnit {
    final byte[] config;
    final byte[] picture;
    final byte[] raw;
    final byte[] sps;
    final byte[] pps;
    final boolean idr;
    private AvcAccessUnit(byte[] config, byte[] picture, byte[] raw, byte[] sps, byte[] pps, boolean idr) {
        this.config = config; this.picture = picture; this.raw = raw;
        this.sps = sps; this.pps = pps; this.idr = idr;
    }
    private static int prefix(byte[] b, int p) {
        if (p + 2 < b.length && b[p] == 0 && b[p + 1] == 0) {
            if (b[p + 2] == 1) return 3;
            if (p + 3 < b.length && b[p + 2] == 0 && b[p + 3] == 1) return 4;
        }
        return 0;
    }
    static AvcAccessUnit copy(ByteBuffer borrowed) {
        byte[] data = new byte[borrowed.remaining()]; borrowed.duplicate().get(data);
        ByteArrayOutputStream csd = new ByteArrayOutputStream(), frame = new ByteArrayOutputStream();
        byte[] sps = null, pps = null;
        boolean idr = false, vcl = false;
        int start = 0;
        while (start < data.length && prefix(data, start) == 0 && data[start] == 0) start++;
        while (start < data.length) {
            int size = prefix(data, start), nal = start + size;
            if (size == 0 || nal >= data.length) throw new IllegalArgumentException("无效 Annex-B access unit");
            int end = nal + 1;
            while (end < data.length && prefix(data, end) == 0) end++;
            int type = data[nal] & 31;
            if (type == 7) {
                byte[] patched = patchSps(Arrays.copyOfRange(data, nal, end));
                csd.write(0); csd.write(0); csd.write(0); csd.write(1); csd.write(patched, 0, patched.length);
                sps = patched;
            } else if (type == 8) {
                csd.write(data, start, end - start);
                pps = Arrays.copyOfRange(data, nal, end);
            }
            else { frame.write(data, start, end - start); if (type >= 1 && type <= 5) vcl = true; }
            idr |= type == 5;
            start = end;
        }
        if (!vcl && csd.size() == 0) throw new IllegalArgumentException("access unit 缺少图像或参数集");
        return new AvcAccessUnit(csd.toByteArray(), vcl ? frame.toByteArray() : new byte[0], data, sps, pps, idr);
    }

    // 只重写 VUI 的缓冲限制；高 profile、缩放矩阵、HRD 及色彩信息按原位保留。
    static byte[] patchSps(byte[] nal) {
        try {
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            int zeros = 0;
            for (int i = 1; i < nal.length; i++) {
                int b = nal[i] & 255;
                if (zeros >= 2 && b == 3) { zeros = 0; continue; }
                raw.write(b); zeros = b == 0 ? zeros + 1 : 0;
            }
            Bits r = new Bits(raw.toByteArray());
            int profile = r.read(8); r.read(8); r.read(8); r.ue();
            if (Arrays.binarySearch(new int[]{44, 83, 86, 100, 110, 118, 122, 128, 134, 135, 138, 139, 144, 244}, profile) >= 0) {
                int chroma = r.ue(); if (chroma == 3) r.read(1);
                r.ue(); r.ue(); r.read(1);
                if (r.read(1) != 0) for (int i = 0; i < (chroma == 3 ? 12 : 8); i++) {
                    if (r.read(1) != 0) {
                        int last = 8, next = 8;
                        for (int j = 0; j < (i < 6 ? 16 : 64); j++) {
                            if (next != 0) next = (last + r.se() + 256) % 256;
                            if (next != 0) last = next;
                        }
                    }
                }
            }
            r.ue(); int order = r.ue();
            if (order == 0) r.ue();
            else if (order == 1) { r.read(1); r.se(); r.se(); int count = r.ue(); for (int i = 0; i < count; i++) r.se(); }
            int references = r.ue(); r.read(1); r.ue(); r.ue();
            if (r.read(1) == 0) r.read(1);
            r.read(1); if (r.read(1) != 0) { r.ue(); r.ue(); r.ue(); r.ue(); }
            int vuiBit = r.pos;
            boolean vui = r.read(1) != 0;
            if (vui) {
                if (r.read(1) != 0 && r.read(8) == 255) { r.read(16); r.read(16); }
                if (r.read(1) != 0) r.read(1);
                if (r.read(1) != 0) { r.read(3); r.read(1); if (r.read(1) != 0) { r.read(8); r.read(8); r.read(8); } }
                if (r.read(1) != 0) { r.ue(); r.ue(); }
                if (r.read(1) != 0) { r.read(32); r.read(32); r.read(1); }
                boolean nalHrd = r.read(1) != 0; if (nalHrd) r.hrd();
                boolean vclHrd = r.read(1) != 0; if (vclHrd) r.hrd();
                if (nalHrd || vclHrd) r.read(1);
                r.read(1);
                // 已有合法限制原样保留，避免改变带 B 帧流的语义。
                if (r.read(1) != 0) return nal;
            }
            Writer w = new Writer();
            int copyBits = vui ? r.pos - 1 : vuiBit;
            for (int i = 0; i < copyBits; i++) w.bit((r.bytes[i / 8] >>> (7 - i % 8)) & 1);
            if (!vui) { w.bit(1); for (int i = 0; i < 8; i++) w.bit(0); }
            w.bit(1); w.bit(1); w.ue(2); w.ue(1); w.ue(16); w.ue(16); w.ue(0); w.ue(Math.max(1, references));
            w.bit(1); while (w.count % 8 != 0) w.bit(0);
            byte[] rbsp = w.bytes.toByteArray();
            ByteArrayOutputStream escaped = new ByteArrayOutputStream(); escaped.write(nal[0]); zeros = 0;
            for (byte b : rbsp) {
                int value = b & 255;
                if (zeros >= 2 && value <= 3) { escaped.write(3); zeros = 0; }
                escaped.write(value); zeros = value == 0 ? zeros + 1 : 0;
            }
            return escaped.toByteArray();
        } catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("无效 H.264 SPS", invalid); }
    }
    private static final class Bits {
        final byte[] bytes; int pos;
        Bits(byte[] b) { bytes = b; }
        int read(int n) {
            if (pos + n > bytes.length * 8) throw new IllegalArgumentException("SPS 截断");
            int value = 0; while (n-- > 0) { value = (value << 1) | ((bytes[pos / 8] >>> (7 - pos % 8)) & 1); pos++; }
            return value;
        }
        int ue() { int zeros = 0; while (read(1) == 0) if (++zeros > 25) throw new IllegalArgumentException("SPS Exp-Golomb 溢出"); return (1 << zeros) - 1 + read(zeros); }
        int se() { int n = ue(); return (n & 1) == 0 ? -(n / 2) : (n + 1) / 2; }
        void hrd() { int n = ue(); if (n > 31) throw new IllegalArgumentException("SPS HRD 溢出"); read(8); for (int i = 0; i <= n; i++) { ue(); ue(); read(1); } read(20); }
    }
    private static final class Writer {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(); int count, pending;
        void bit(int bit) { pending = (pending << 1) | bit; if (++count % 8 == 0) { bytes.write(pending); pending = 0; } }
        void ue(int value) { int n = value + 1, bits = 32 - Integer.numberOfLeadingZeros(n); for (int i = 1; i < bits; i++) bit(0); for (int i = bits - 1; i >= 0; i--) bit((n >>> i) & 1); }
    }
}
