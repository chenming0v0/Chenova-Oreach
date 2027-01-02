// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import com.limelight.nvstream.jni.MoonBridge;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Converts framed AVC/HEVC Annex-B access units; AV1 remains opaque low-overhead OBU data. */
final class AnnexBUnits {
    static final class Parameter {
        final byte[] bytes;
        final int type;
        Parameter(byte[] bytes, int type) { this.bytes = bytes; this.type = type; }
    }
    final List<Parameter> parameters = new ArrayList<>();
    byte[] picture;
    boolean idr;

    static AnnexBUnits copy(ByteBuffer borrowed, String codec, boolean keyFrame) {
        ByteBuffer view = borrowed.duplicate();
        byte[] data = new byte[view.remaining()];
        view.get(data);
        AnnexBUnits result = new AnnexBUnits();
        if ("av1".equals(codec)) {
            if (data.length == 0) throw new IllegalArgumentException("空 AV1 OBU access unit");
            result.picture = data;
            result.idr = keyFrame;
            return result;
        }
        boolean hevc = "hevc".equals(codec);
        if (!hevc && !"h264".equals(codec)) throw new IllegalArgumentException("未知 video codec");
        ByteArrayOutputStream picture = new ByteArrayOutputStream(data.length);
        int start = nextStart(data, 0);
        if (start < 0) throw new IllegalArgumentException("缺少 Annex-B 起始码");
        for (int i = 0; i < start; i++) {
            if (data[i] != 0) throw new IllegalArgumentException("Annex-B 起始码前存在非零数据");
        }
        boolean hasSlice = false;
        while (start < data.length) {
            int header = start + (data[start + 2] == 1 ? 3 : 4);
            int next = nextStart(data, header);
            int end = next < 0 ? data.length : next;
            if (header >= end || (data[header] & 0x80) != 0 || (hevc && header + 1 >= end) ||
                    (hevc && (data[header + 1] & 0x07) == 0))
                throw new IllegalArgumentException("无效 video NAL 头");
            int type = hevc ? ((data[header] >> 1) & 0x3f) : (data[header] & 0x1f);
            if (hevc && type == 32) {
                result.parameters.add(new Parameter(Arrays.copyOfRange(data, start, end), MoonBridge.BUFFER_TYPE_VPS));
            } else if ((hevc && type == 33) || (!hevc && type == 7)) {
                result.parameters.add(new Parameter(Arrays.copyOfRange(data, start, end), MoonBridge.BUFFER_TYPE_SPS));
            } else if ((hevc && type == 34) || (!hevc && type == 8)) {
                result.parameters.add(new Parameter(Arrays.copyOfRange(data, start, end), MoonBridge.BUFFER_TYPE_PPS));
            } else {
                picture.write(data, start, end - start);
                hasSlice |= hevc ? type <= 31 : (type == 1 || type == 5);
                result.idr |= hevc ? type >= 16 && type <= 23 : type == 5;
            }
            start = end;
        }
        if (!hasSlice) throw new IllegalArgumentException("AU 没有 video picture slice");
        if (keyFrame && !result.idr) throw new IllegalArgumentException("随机访问标记与 video access unit 不一致");
        result.picture = picture.toByteArray();
        return result;
    }

    private static int nextStart(byte[] data, int from) {
        for (int i = from; i + 2 < data.length; i++) {
            if (data[i] != 0 || data[i + 1] != 0) continue;
            if (data[i + 2] == 1) return i;
            if (i + 3 < data.length && data[i + 2] == 0 && data[i + 3] == 1) return i;
        }
        return -1;
    }
}
