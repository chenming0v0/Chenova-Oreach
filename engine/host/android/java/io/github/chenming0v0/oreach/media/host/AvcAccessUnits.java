// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

/** 仅转换编码器输出的 AVC 封装；RTP、FEC 与网络加密仍由 Sunshine 执行。 */
public final class AvcAccessUnits {
    private int lengthBytes;
    private final Map<Integer, byte[]> sps = new HashMap<>(), pps = new HashMap<>();
    private final Map<Integer, Integer> ppsSps = new HashMap<>();
    /** AVC 参数集与 slice header 的有界 Exp-Golomb 读取。 */
    private static final class Bits {
        private final byte[] data; private int bit;
        Bits(byte[] nal, int skip) {
            ByteArrayOutputStream rbsp = new ByteArrayOutputStream(); int zeros=0;
            for(int i=1;i<nal.length;i++) {
                int value=nal[i]&255;
                if(zeros==2 && value==3) { zeros=0; continue; }
                rbsp.write(value); zeros=value==0 ? zeros+1 : 0;
            }
            data=rbsp.toByteArray(); bit=skip*8;
        }
        int next() {
            if(bit>=data.length*8) throw new IllegalArgumentException("Truncated AVC header");
            return (data[bit/8] >>> (7-(bit++%8))) & 1;
        }
        int ue() {
            int zeros=0; while(next()==0) if(++zeros>24) throw new IllegalArgumentException("Invalid AVC integer");
            int value=1; for(int i=0;i<zeros;i++) value=(value<<1)|next(); return value-1;
        }
    }
    public static final class Unit {
        public final byte[] bytes;
        public final boolean idr;
        Unit(byte[] bytes, boolean idr) { this.bytes = bytes; this.idr = idr; }
    }
    private static int startCode(byte[] b, int p) {
        if (p + 3 <= b.length && b[p] == 0 && b[p+1] == 0) {
            if (b[p+2] == 1) return 3;
            if (p + 4 <= b.length && b[p+2] == 0 && b[p+3] == 1) return 4;
        }
        return 0;
    }
    private static int be16(byte[] b, int p) {
        if (p + 2 > b.length) throw new IllegalArgumentException("Truncated AVC configuration");
        return ((b[p] & 255) << 8) | (b[p+1] & 255);
    }
    private List<byte[]> split(byte[] bytes, boolean config) {
        List<byte[]> result = new ArrayList<>();
        if (config && bytes.length >= 7 && bytes[0] == 1) {
            lengthBytes = (bytes[4] & 3) + 1;
            int p = 6, count = bytes[5] & 31;
            for (int group = 0; group < 2; group++) {
                for (int n = 0; n < count; n++) {
                    int size = be16(bytes, p); p += 2;
                    if (size == 0 || p + size > bytes.length) throw new IllegalArgumentException("Invalid AVC configuration NAL");
                    result.add(Arrays.copyOfRange(bytes, p, p + size)); p += size;
                }
                if (group == 0) {
                    if (p >= bytes.length) throw new IllegalArgumentException("Missing PPS count");
                    count = bytes[p++] & 255;
                }
            }
            return result;
        }
        if (lengthBytes != 0) {
            for (int p = 0; p < bytes.length;) {
                if (p + lengthBytes > bytes.length) throw new IllegalArgumentException("Truncated AVC NAL length");
                long size = 0;
                for (int i = 0; i < lengthBytes; i++) size = (size << 8) | (bytes[p++] & 255);
                if (size <= 0 || size > bytes.length - p) throw new IllegalArgumentException("Invalid AVC NAL length");
                result.add(Arrays.copyOfRange(bytes, p, p + (int)size)); p += (int)size;
            }
            return result;
        }
        if (startCode(bytes, 0) != 0) {
            int p = 0;
            while (p < bytes.length) {
                int prefix = startCode(bytes, p);
                if (prefix == 0) throw new IllegalArgumentException("Invalid Annex B prefix");
                int begin = p + prefix, end = begin;
                while (end < bytes.length && startCode(bytes, end) == 0) end++;
                int nalEnd = end;
                while (nalEnd > begin && bytes[nalEnd-1] == 0) nalEnd--;
                if (nalEnd > begin) result.add(Arrays.copyOfRange(bytes, begin, nalEnd));
                p = end;
            }
            return result;
        }
        // 单独的 CSD NAL 必须确认为 SPS/PPS；视频帧不猜测长度字段。
        if (config && bytes.length > 1 && ((bytes[0] & 31) == 7 || (bytes[0] & 31) == 8)) {
            result.add(bytes); return result;
        }
        throw new IllegalArgumentException("Unknown AVC output framing");
    }
    public void configuration(byte[] bytes) { normalize(bytes, true); }
    public Unit normalize(byte[] bytes, boolean config) {
        boolean idr = false, frame = false;
        Integer requiredPps = null;
        List<byte[]> nals = split(bytes, config);
        for (byte[] nal : nals) {
            int type = nal[0] & 31;
            if (type == 7) {
                int id=new Bits(nal,3).ue();
                if(id>31) throw new IllegalArgumentException("Invalid SPS id");
                sps.put(id,nal.clone());
            }
            if (type == 8) {
                Bits bits=new Bits(nal,0); int id=bits.ue(), parent=bits.ue();
                if(id>255 || parent>31) throw new IllegalArgumentException("Invalid PPS id");
                pps.put(id,nal.clone()); ppsSps.put(id,parent);
            }
            if (type == 5) {
                Bits bits=new Bits(nal,0); bits.ue(); bits.ue(); int id=bits.ue();
                if(requiredPps!=null && requiredPps!=id) throw new IllegalArgumentException("Mixed IDR parameter sets");
                requiredPps=id;
            }
            idr |= type == 5; frame |= type >= 1 && type <= 5;
        }
        if (!frame) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (idr) {
            byte[] picture=pps.get(requiredPps), sequence=sps.get(ppsSps.get(requiredPps));
            if(picture==null || sequence==null) throw new IllegalArgumentException("IDR has no matching SPS/PPS");
            append(out,sequence); append(out,picture);
        }
        for (byte[] nal : nals) if ((nal[0] & 31) != 7 && (nal[0] & 31) != 8) append(out, nal);
        return new Unit(out.toByteArray(), idr);
    }
    private static void append(ByteArrayOutputStream out, byte[] nal) {
        out.write(0); out.write(0); out.write(0); out.write(1); out.write(nal, 0, nal.length);
    }
}
