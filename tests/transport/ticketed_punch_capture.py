# SPDX-License-Identifier: AGPL-3.0-only
"""只解析被动捕获的 Ethernet/IPv4/UDP；原始含票 PCAP 仅保存在临时目录。"""
import socket
import struct
import zlib
from ticketed_punch_checks import digest, require

COOKIE = 0x2112A442


def stun(data):
    require(len(data) >= 20, "short_stun")
    kind, length, cookie = struct.unpack("!HHI", data[:8])
    require(cookie == COOKIE and length % 4 == 0 and length + 20 == len(data), "stun_header")
    result = {"transaction": data[8:20].hex(), "payload_sha256": digest(data)}
    attrs = {}
    offset = 20
    while offset < len(data):
        require(offset + 4 <= len(data), "short_stun_attr")
        code, size = struct.unpack("!HH", data[offset:offset + 4])
        end = offset + 4 + size
        padded = (end + 3) & ~3
        require(padded <= len(data) and code not in attrs, "stun_attr_length_or_duplicate")
        attrs[code] = data[offset + 4:end]
        if code == 0x8028:
            require(size == 4 and padded == len(data), "stun_fingerprint_last")
            require(int.from_bytes(attrs[code], "big") == zlib.crc32(data[:offset]) ^ 0x5354554E,
                    "stun_fingerprint")
        offset = padded
    if kind == 0x11:
        # 既有 Ornova 在 QUIC 建连前发送标准 Binding Indication；它不是携票申请。
        require(set(attrs) == {0x8028}, "stun_indication_attributes")
        return {**result, "kind": "stun_indication"}
    if kind == 1:
        require(len(data) <= 576 and set(attrs) == {6, 0x8028}, "ticketed_stun_attributes")
        require(attrs[6].startswith(b"p1."), "ticket_username_missing")
        return {**result, "kind": "stun_request", "ticket_sha256": digest(attrs[6])}
    require(kind == 0x101 and 0x20 in attrs and len(attrs[0x20]) == 8, "stun_success_required")
    value = attrs[0x20]
    require(value[:2] == b"\0\1", "stun_mapping_family")
    ip = (int.from_bytes(value[4:], "big") ^ COOKIE).to_bytes(4, "big")
    port = int.from_bytes(value[2:4], "big") ^ (COOKIE >> 16)
    return {**result, "kind": "stun_response", "mapped": [socket.inet_ntoa(ip), port]}


def read_pcap(raw):
    require(len(raw) >= 24 and raw[:4] == b"\xd4\xc3\xb2\xa1", "pcap_little_endian_microseconds_required")
    major, minor, _, _, snaplen, link = struct.unpack("<HHIIII", raw[4:24])
    require((major, minor) == (2, 4) and link == 1 and snaplen >= 65535, "pcap_ethernet_required")
    packets = []
    offset = 24
    while offset < len(raw):
        require(offset + 16 <= len(raw), "pcap_truncated_record")
        seconds, micros, included, original = struct.unpack("<IIII", raw[offset:offset + 16])
        offset += 16
        require(included == original and offset + included <= len(raw), "pcap_truncated_packet")
        frame = raw[offset:offset + included]
        offset += included
        require(len(frame) >= 14, "short_ethernet")
        if frame[12:14] != b"\x08\x00":
            continue
        ip = frame[14:]
        require(len(ip) >= 20 and ip[0] >> 4 == 4, "short_ipv4")
        if ip[9] != 17:
            continue
        header = (ip[0] & 15) * 4
        size = int.from_bytes(ip[2:4], "big")
        require(header >= 20 and size <= len(ip) and size >= header + 8, "ipv4_length")
        require(int.from_bytes(ip[6:8], "big") & 0x3FFF == 0, "fragmented_udp")
        udp = ip[header:size]
        source, target, size, _ = struct.unpack("!HHHH", udp[:8])
        require(size == len(udp), "udp_length")
        data = udp[8:]
        item = {"time": seconds + micros / 1_000_000,
                "source": [socket.inet_ntoa(ip[12:16]), source],
                "destination": [socket.inet_ntoa(ip[16:20]), target]}
        if len(data) >= 8 and data[4:8] == COOKIE.to_bytes(4, "big"):
            item.update(stun(data))
        elif data and data[0] & 0x40:
            item.update(kind="quic", payload_sha256=digest(data), bytes=len(data))
        else:
            continue
        packets.append(item)
    return packets
