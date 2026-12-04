# SPDX-License-Identifier: AGPL-3.0-only
"""从 ffprobe 来源表与实际 C ABI 事件验收；读取文件，不运行媒体。"""
import json
from pathlib import Path

FRAME_COUNT, FPS = 48, 12
INDEX_BASE, PTS_BASE = 2**32 + 100, 2**33
DECODED, PRESENTED, STATISTICS, ERROR, IDR = 5, 6, 8, 9, 11


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sections(text, section):
    records, current = [], None
    for line in text.splitlines():
        if line == f"[{section}]":
            require(current is None, "ffprobe 区段嵌套错误")
            current = {}
        elif line == f"[/{section}]":
            require(current is not None, "ffprobe 区段不完整")
            records.append(current)
            current = None
        elif current is not None and "=" in line:
            key, value = line.split("=", 1)
            current.setdefault(key, value)
    require(current is None and records, "缺少完整 ffprobe 元数据")
    return records


def number(record, key):
    value = record[key]
    require(isinstance(value, str) and value.isascii() and value.isdigit(), f"ffprobe 缺少可信 {key}")
    return int(value)


def identity_table(packets, frames, stream_size, reordered=True):
    require(len(packets) == len(frames) == FRAME_COUNT, "重排夹具必须恰有 48 个 AU 和输出帧")
    units, by_offset, end = [], {}, 0
    for i, packet in enumerate(packets):
        offset, size = number(packet, "pos"), number(packet, "size")
        require(offset == end and size > 0 and end + size <= stream_size, "packet 边界未完整分割 Annex-B")
        by_offset[offset] = i
        units.append(dict(decode_order=i, offset=offset, size=size, frame_index=INDEX_BASE + i,
                          key="K" in packet["flags"]))
        end += size
    require(end == stream_size and units[0]["key"], "码流长度或首个 IDR 来源错误")
    seen, presentation = set(), []
    for display, frame in enumerate(frames):
        offset = number(frame, "pkt_pos")
        require(offset in by_offset and offset not in seen, "输出帧缺少唯一输入 AU 来源")
        seen.add(offset)
        unit = units[by_offset[offset]]
        require(number(frame, "pkt_size") == unit["size"], "输出帧 packet 长度错误")
        require(number(frame, "key_frame") == int(unit["key"]), "关键帧来源不一致")
        require(number(frame, "width") == 640 and number(frame, "height") == 360, "夹具尺寸错误")
        require(frame["pict_type"] in ("I", "P", "B"), "未知 H264 帧类型")
        unit.update(presentation_order=display, pts_us=PTS_BASE + display * 1000000 // FPS,
                    pict_type=frame["pict_type"])
        presentation.append(unit["decode_order"])
    if reordered:
        require(any(u["pict_type"] == "B" for u in units), "夹具没有真实 B 帧")
        require(presentation != list(range(FRAME_COUNT)), "夹具没有实际帧重排")
    else:
        require(not any(u["pict_type"] == "B" for u in units), "完整 Moonlight 低延迟夹具不能含 B 帧")
        require(presentation == list(range(FRAME_COUNT)), "低延迟夹具出现重排")
    return units, presentation


def check_events(units, presentation, events, summary, name):
    reordered = name == "bridge"
    require(any(u["pict_type"] == "B" for u in units) == reordered, "场景与码流合同不一致")
    require((presentation != list(range(FRAME_COUNT))) == reordered, "场景与重排合同不一致")
    submitted = 12 if name == "hidden" else FRAME_COUNT
    require(summary["submitted"] == submitted, "提交数量不匹配")
    media_id = {"bridge": 2981, "present": 2982, "hidden": 2983}[name]
    expected = [units[i] for i in presentation]
    by_index = {u["frame_index"]: u for u in units[:submitted]}
    decoded, presented, stats = [], [], []
    for event in events:
        require(event["media_id"] == media_id and event["generation"] == 1, "事件串入其他 sink 生命周期")
        kind = event["kind"]
        require(kind not in (ERROR, IDR), "重排场景产生 decoder 错误或 IDR 请求")
        if kind in (DECODED, PRESENTED):
            index = event["frame_index"]
            require(index in by_index, "事件包含未知或被截断的 64 位 index")
            unit = by_index[index]
            require(event["pts_us"] == unit["pts_us"], "事件 PTS 与 AU 身份错配或被截断")
            if kind == DECODED:
                require(len(decoded) < len(expected) and index == expected[len(decoded)]["frame_index"],
                        "decoded 顺序与 ffprobe 输出身份不符；可能退回 FIFO 关联")
                require(index not in decoded, "重复 decoded 事件")
                decoded.append(index)
            else:
                require(index in decoded and index not in presented, "呈现未解码帧或重复计数")
                require(event["monotonic_us"] > 0, "呈现缺少实际时间")
                require(not presented or unit["presentation_order"] > by_index[presented[-1]]["presentation_order"],
                        "呈现顺序回退")
                presented.append(index)
        elif kind == STATISTICS:
            stats.append(json.loads(event["payload"]))
    if reordered:
        require(submitted - 3 <= len(decoded) < submitted, "缺少真实解码覆盖或 stop 前没有缓冲尾帧")
        require(any(a > b for a, b in zip(decoded, decoded[1:])), "实际 receive 没有观察到重排")
    else:
        require(len(decoded) == submitted, "低延迟码流必须完整解码所有提交帧")
    require(not presented if name == "hidden" else len(presented) >= 12, "实际 Present 覆盖不足")
    if presented and reordered:
        require(any(a > b for a, b in zip(presented, presented[1:])), "实际呈现身份没有观察到重排")
    require(summary["decoded"] == len(decoded) and summary["presented"] == len(presented), "摘要与原始事件不符")
    require(stats, "缺少 stop/最后引用释放后的统计")
    final = stats[-1]
    require(final["frames_received"] == submitted and final["frames_decoded"] == len(decoded)
            and final["frames_presented"] == len(presented), "最终统计与提交/事件不符")
    require(final["video_packets_dropped"] == submitted - len(presented), "未呈现 tag 丢失或重复释放计数")
    require(final["decoder_name"] == "moonlight-h264-software", "未使用目标真实 FFmpeg 软件解码器")
    if name == "bridge":
        require(summary["kind"] == "real_ffmpeg_bridge_lifecycle", "生命周期证据类型错误")
        expected_presented = [i for i in decoded if by_index[i]["presentation_order"] % 2 == 0]
        require(presented == expected_presented, "bridge 重复呈现调用未覆盖指定输出")
        require(summary["present_calls"] == 2 * len(presented), "没有实际重复调用呈现接点")
        require(summary["held_index"] in decoded and summary["held_index"] not in presented, "未保留未呈现帧引用")
        require(summary["dropped_before_last_unref"] + 1 == summary["dropped_after_last_unref"]
                == final["video_packets_dropped"], "最后引用释放未恰好计一次 dropped")
    else:
        require(summary["kind"] == "windows_low_delay_sink" and summary["hidden"] == (name == "hidden"), "sink 场景错误")
        require(summary["idle_presented"] == len(presented), "空闲重绘重复计数")
        require(0 <= summary["cleanup_us"] < 10000000 and summary["cleanup_completed"], "stop/cleanup 未及时完成")
        require(summary["hwnd_preserved"] and summary["stale_handle_rejected"], "sink 所有权回收错误")
        require(summary["events_after_destroy"] == len(events), "destroy 后仍有事件回调")
    return dict(submitted=submitted, decoded=len(decoded), presented=len(presented), dropped=final["video_packets_dropped"])


def read_identity(root: Path, reordered):
    packets = sections((root / "packets.txt").read_text(encoding="utf-8"), "PACKET")
    frames = sections((root / "frames.txt").read_text(encoding="utf-8"), "FRAME")
    stream = (root / "fixture.h264").read_bytes()
    streams = sections((root / "stream.txt").read_text(encoding="utf-8"), "STREAM")
    require(len(streams) == 1 and streams[0]["codec_name"] == "h264", "夹具不是单路 H264")
    require(number(streams[0], "width") == 640 and number(streams[0], "height") == 360, "码流尺寸错误")
    if reordered:
        require(number(streams[0], "has_b_frames") > 0, "ffprobe 未确认真实 B 帧")
    else:
        require(number(streams[0], "has_b_frames") == 0 and number(streams[0], "refs") == 1,
                "完整 Moonlight 低延迟夹具必须无 B 帧且单参考帧")
    units, presentation = identity_table(packets, frames, len(stream), reordered)
    for unit in units:
        start = unit["offset"]
        require(stream[start:start + 4].startswith((b"\x00\x00\x01", b"\x00\x00\x00\x01")), "AU 缺少 Annex-B 起始码")
    table = json.loads((root / "input.json").read_text(encoding="utf-8"))
    contract = "h264-bframe-identity" if reordered else "moonlight-h264-low-delay"
    require(table == dict(kind="ffprobe_au_identity", stream_contract=contract, fps=FPS, units=units),
            "输入身份表与独立 ffprobe 来源或码流合同不符")
    return units, presentation


def verify_reorder(root: Path):
    identities = {True: read_identity(root, True), False: read_identity(root / "low-delay", False)}
    result = {}
    for name in ("bridge", "present", "hidden"):
        source = root if name == "bridge" else root / "low-delay"
        summary = json.loads((source / f"{name}.json").read_text(encoding="utf-8"))
        events = [json.loads(line) for line in (source / f"{name}-events.jsonl").read_text(encoding="utf-8").splitlines()]
        result[name] = check_events(*identities[name == "bridge"], events, summary, name)
    from .verify_restore import check_restore
    source = root / "low-delay"
    try:
        summary = json.loads((source / "restore.json").read_text(encoding="utf-8"))
        records = [json.loads(line) for line in (source / "restore-events.jsonl").read_text(encoding="utf-8").splitlines()]
    except FileNotFoundError as error:
        raise ValueError("同 sink 隐藏恢复场景尚未运行或证据缺失：" + str(error)) from error
    result["restore"] = check_restore(*identities[False], records, summary)
    print("真实 B 帧桥接、完整低延迟播放、同 sink 隐藏恢复与 stop/tag 回收证据通过：" + json.dumps(result))
    return result
