// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.host;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** 云端 JVM 局部测试：封装转换正确不等于系统采集成功。 */
public final class AvcAccessUnitsTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static byte[] annex(byte[]... nals) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] nal : nals) { out.write(0); out.write(0); out.write(0); out.write(1); out.write(nal, 0, nal.length); }
        return out.toByteArray();
    }
    private static void rejects(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("应拒绝损坏或未知封装");
    }
    public static void main(String[] args) {
        byte[] sps = {0x67, 0x42, 0, 0x1e, (byte)0x80}, pps = {0x68, (byte)0xc0}, idr = {0x65, (byte)0xb8};
        AvcAccessUnits avc = new AvcAccessUnits();
        check(avc.normalize(annex(sps, pps), true) == null, "配置不得作为普通视频帧");
        AvcAccessUnits.Unit first = avc.normalize(annex(idr), false);
        check(first.idr && Arrays.equals(first.bytes, annex(sps, pps, idr)), "IDR 应附带 SPS/PPS");
        byte[] predicted = {0x41, (byte)0xe0};
        check(!avc.normalize(annex(predicted), false).idr, "P 帧不应标为 IDR");
        rejects(() -> new AvcAccessUnits().normalize(annex(idr), false));
        rejects(() -> new AvcAccessUnits().normalize(new byte[]{0x65, 1}, false));
        byte[] config = {1, 0x42, 0, 0x1e, (byte)0xff, (byte)0xe1, 0, 5,
            0x67, 0x42, 0, 0x1e, (byte)0x80, 1, 0, 2, 0x68, (byte)0xc0};
        AvcAccessUnits length = new AvcAccessUnits(); length.configuration(config);
        check(Arrays.equals(length.normalize(new byte[]{0,0,0,2,0x65,(byte)0xb8}, false).bytes,
            annex(sps,pps,idr)), "avcC 指定的长度封装应正确转换");
        // 长度 0x00000102 不能误判为三字节 Annex B 起始码。
        byte[] collision = new byte[4 + 258]; collision[2]=1; collision[3]=2; collision[4]=0x41;
        Arrays.fill(collision, 5, collision.length, (byte)0x55);
        check(length.normalize(collision, false).bytes.length == collision.length, "长度字段与 start code 歧义");
        rejects(() -> length.normalize(new byte[]{0,0,0,8,0x65}, false));
        rejects(() -> length.configuration(new byte[]{1,0x42,0,0x1e,(byte)0xff,(byte)0xe1,0}));
        AvcAccessUnits separate = new AvcAccessUnits(); separate.configuration(sps); separate.configuration(pps);
        check(separate.normalize(new byte[]{0,0,1,0x65,(byte)0xb8}, false).idr, "分离 CSD 与三字节起始码");
        byte[] sps1={0x67,0x42,0,0x1e,0x40}, pps1={0x68,0x48}, idr1={0x65,(byte)0xb4};
        separate.configuration(sps1); separate.configuration(pps1);
        check(Arrays.equals(separate.normalize(annex(idr), false).bytes, annex(sps,pps,idr)),
            "新参数集不能替换仍被旧IDR引用的参数集");
        check(Arrays.equals(separate.normalize(annex(idr1), false).bytes, annex(sps1,pps1,idr1)),
            "IDR必须选择其PPS引用的SPS");
        System.out.println("AVC framing unit checks passed; no capture or transport was exercised");
    }
}
