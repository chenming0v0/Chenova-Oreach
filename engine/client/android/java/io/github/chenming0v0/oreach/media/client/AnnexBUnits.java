// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client;

import com.limelight.nvstream.jni.MoonBridge;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 仅将冻结 ABI 的完整 AVC AU 还原成上游 bufferList；NAL 内容不作任何改写。 */
final class AnnexBUnits {
    static final class Parameter {
        final byte[] bytes;
        final int type;
        Parameter(byte[] bytes, int type) { this.bytes = bytes; this.type = type; }
    }
    final List<Parameter> parameters = new ArrayList<>();
    byte[] picture;
    boolean idr;

    static AnnexBUnits copy(ByteBuffer borrowed) {
        ByteBuffer view = borrowed.duplicate();
        byte[] data = new byte[view.remaining()];
        view.get(data);
        AnnexBUnits result = new AnnexBUnits();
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
            if (header >= end || (data[header] & 0x80) != 0) {
                throw new IllegalArgumentException("无效 AVC NAL 头");
            }
            int type = data[header] & 0x1f;
            if (type == 7 || type == 8) {
                result.parameters.add(new Parameter(Arrays.copyOfRange(data, start, end),
                        type == 7 ? MoonBridge.BUFFER_TYPE_SPS : MoonBridge.BUFFER_TYPE_PPS));
            } else {
                picture.write(data, start, end - start);
                hasSlice |= type == 1 || type == 5;
                result.idr |= type == 5;
            }
            start = end;
        }
        if (!hasSlice) throw new IllegalArgumentException("AU 没有 AVC 图像 slice");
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
