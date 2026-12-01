# SPDX-License-Identifier: AGPL-3.0-only
"""同 sink 隐藏恢复的阶段证据合同；仅读取 JSON/ffprobe 来源，不执行媒体。"""
import json

from .verify import DECODED, PRESENTED, STATISTICS, ERROR, IDR, FRAME_COUNT, FPS, INDEX_BASE, PTS_BASE, require

PHASES = ("visible", "hide_requested", "hidden", "hidden_drained", "show_requested", "restored",
          "idle_begin", "idle_end", "stop", "cleaned", "destroyed", "quiet")
IDENTITY = ("hwnd", "owner", "video_userdata")
CONTEXT = ("media_id", "wire_media_id", "generation")


def check_restore(units, presentation, records, summary):
    require(len(units) == FRAME_COUNT and presentation == list(range(FRAME_COUNT))
            and all(u["pict_type"] != "B" for u in units), "恢复场景必须使用原 low-delay 合同")
    require(summary["kind"] == "windows_same_sink_hidden_restore", "恢复场景摘要类型错误")
    phases, inputs, results, decoded, presented, stats, requests = {}, [], {}, {}, {}, [], []
    phase, identity, pending, previous_time, event_count, handled_requests = None, None, None, 0, 0, 0
    for record in records:
        at = record["observed_us"]
        require(at > 0 and at >= previous_time, "恢复日志缺少单调观察时钟")
        previous_time = at
        require(tuple(record[k] for k in CONTEXT) == (371, 371, 1), "恢复事件/阶段偷换 context 或 generation")
        kind = record["record"]
        if kind != "event":
            current = tuple(record[k] for k in IDENTITY)
            if identity is None:
                identity = current
            require(all(v > 0 for v in current) and current == identity, "恢复阶段偷换 HWND/handle/userdata")
            require((record["decoded"], record["presented"], record["event_count"]) ==
                    (len(decoded), len(presented), event_count), "阶段快照与实际回调计数不符")
        if kind == "phase":
            require(len(phases) < len(PHASES) and record["phase"] == PHASES[len(phases)], "恢复阶段缺失、重复或顺序错误")
            require(pending is None, "阶段边界缺少 submit 返回")
            phase = record["phase"]
            require(record["visible"] == (phase not in ("hidden", "hidden_drained", "show_requested")),
                    "恢复阶段窗口可见性错误")
            phases[phase] = record
        elif kind == "submit":
            sequence = len(inputs)
            expected_phase = "visible" if sequence < 12 else "hidden" if sequence < 24 else "restored"
            require(sequence < FRAME_COUNT and pending is None and record["sequence"] == sequence
                    and record["phase"] == phase == expected_phase, "提交缺失或不在真实窗口阶段内")
            require(record["visible"] == (phase != "hidden"), "提交时窗口可见性错误")
            require(record["frame_index"] == INDEX_BASE + sequence and
                    record["pts_us"] == PTS_BASE + sequence * 1000000 // FPS, "恢复提交复用旧身份或错误 PTS")
            count = record["idr_requests"]
            require(handled_requests <= count <= len(requests), "IDR 请求计数缺少实际回调")
            restart = count > handled_requests or (sequence > 0 and results[sequence - 1] == 1)
            source = 0 if not inputs or restart else inputs[-1]["source_au"] + 1
            require(not restart or phase == "restored", "恢复前不应需要 IDR")
            require(record["source_au"] == source and 0 <= source < FRAME_COUNT, "恢复 AU 不连续或无请求重放 IDR")
            unit = units[source]
            require(record["offset"] == unit["offset"] and record["size"] == unit["size"]
                    and record["flags"] == int(unit["key"]), "恢复 AU 来源或原始 flags 被修改")
            require(not restart or unit["key"], "恢复请求没有使用夹具内有效 IDR")
            handled_requests = count
            inputs.append(record)
            pending = sequence
        elif kind == "submit_result":
            require(pending is not None and record["sequence"] == pending, "提交返回缺失、重复或错配")
            require(record["visible"] == (phase != "hidden"), "提交返回时窗口可见性错误")
            result = record["result"]
            require(result == 0 or (phase == "restored" and result == 1), "恢复提交返回错误")
            results[pending] = result
            pending = None
        elif kind == "event":
            event_count += 1
            event = record["kind"]
            require(event != ERROR and record["status"] == 0, "恢复场景产生 decoder/renderer 错误")
            require(phase not in ("cleaned", "destroyed", "quiet"), "cleanup/join 后仍有回调")
            if event in (DECODED, PRESENTED):
                index = record["frame_index"]
                sequence = index - INDEX_BASE
                require(0 <= sequence < len(inputs), "恢复事件没有实际新输入或 64 位身份截断")
                submitted = inputs[sequence]
                require(record["pts_us"] == submitted["pts_us"], "恢复事件 PTS 与提交 AU 错配")
                if event == DECODED:
                    require(index not in decoded and (not decoded or index > max(decoded)), "恢复解码重复或顺序回退")
                    decoded[index] = record
                else:
                    require(index in decoded and index not in presented and (not presented or index > max(presented)),
                            "恢复呈现未解码帧、旧帧重复或顺序回退")
                    require(submitted["observed_us"] <= record["monotonic_us"] <= at,
                            "真实 Present 时间早于提交或晚于回调观察")
                    require(phase not in ("hidden", "hidden_drained"), "隐藏阶段新增 Present")
                    presented[index] = record
            elif event == IDR:
                require(phase in ("show_requested", "restored"), "恢复阶段外出现 IDR 请求")
                requests.append(record)
            elif event == STATISTICS:
                stats.append((phase, record, json.loads(record["payload"])))
        else:
            raise ValueError("未知恢复证据记录类型")
    require(tuple(phases) == PHASES, "恢复阶段不完整")
    require(len(inputs) == len(results) == FRAME_COUNT and pending is None, "恢复提交或返回不完整")
    require(summary["submitted"] == FRAME_COUNT, "恢复提交摘要错误")
    require(phases["visible"]["event_count"] == 0, "初始阶段已有其他输入事件")
    require(phases["hide_requested"]["decoded"] == 12 and phases["hide_requested"]["presented"] > 0,
            "隐藏前缺少真实可见播放")
    require(phases["hidden_drained"]["decoded"] == 24, "隐藏期间没有完整继续解码")
    require(all(phases[p]["presented"] == phases["hide_requested"]["presented"]
                for p in ("hidden", "hidden_drained", "show_requested")), "隐藏期间 Present 计数增长")
    require(phases["hidden_drained"]["observed_us"] > phases["hidden"]["observed_us"], "隐藏区间为空")
    for record in presented.values():
        require(not phases["hidden"]["observed_us"] <= record["monotonic_us"] < phases["show_requested"]["observed_us"],
                "隐藏期间真实 Present 被延迟回调掩盖")
    fresh = [e for index, e in presented.items() if inputs[index - INDEX_BASE]["phase"] == "restored"
             and e["monotonic_us"] >= phases["restored"]["observed_us"]]
    require(fresh, "恢复后没有新提交帧的实际 Present，旧帧不能充作恢复")
    first = fresh[0]
    require((summary["first_restored_frame_index"], summary["first_restored_pts_us"], summary["first_restored_monotonic_us"])
            == (first["frame_index"], first["pts_us"], first["monotonic_us"]), "恢复首帧摘要复用了旧呈现或身份错误")
    require(summary["restore_latency_us"] == first["monotonic_us"] - phases["restored"]["observed_us"],
            "恢复耗时与阶段单调时钟不符")
    require(summary["idr_requests"] == len(requests) and summary["need_idr_returns"] == sum(v == 1 for v in results.values()),
            "恢复 IDR 请求或返回摘要错误")
    for request_number, request in enumerate(requests, 1):
        restarted = [s for s in inputs if s["idr_requests"] >= request_number and s["source_au"] == 0
                     and s["observed_us"] >= request["observed_us"]]
        require(restarted and any(e["frame_index"] >= restarted[0]["frame_index"] for e in fresh),
                "IDR 请求后没有有效 IDR 和新的真实呈现")
    for sequence, result in results.items():
        if result == 1:
            require(sequence + 1 < len(inputs) and inputs[sequence + 1]["source_au"] == 0
                    and any(e["frame_index"] > INDEX_BASE + sequence for e in fresh),
                    "NEED_IDR 返回后没有恢复呈现")
    # 只有恢复期明确失败的提交，或被随后真实 reset/IDR 打断的在途输出，才允许未解码。
    for i, submitted in enumerate(inputs):
        if submitted["frame_index"] in decoded:
            continue
        next_submit = inputs[i + 1]["observed_us"] if i + 1 < len(inputs) else phases["idle_begin"]["observed_us"]
        interrupted = any(submitted["observed_us"] <= e["observed_us"] <= next_submit for e in requests)
        require(submitted["phase"] == "restored" and (results[i] == 1 or interrupted), "恢复输入未完整解码且没有对应 IDR 中断")
    require(summary["decoded"] == len(decoded) and summary["presented"] == len(presented) >= 12,
            "恢复摘要与解码/实际呈现计数不符")
    require(all(phases[p]["presented"] == len(presented) for p in ("idle_begin", "idle_end", "stop", "cleaned", "destroyed", "quiet"))
            and summary["idle_presented"] == len(presented), "恢复空闲重绘或清理新增 Present")
    require(stats and stats[-1][0] == "stop", "缺少 stop/join 后最终资源回收统计")
    final = stats[-1][2]
    require(final["frames_received"] == FRAME_COUNT and final["frames_decoded"] == len(decoded)
            and final["frames_presented"] == len(presented), "恢复最终统计与实际输入/事件不符")
    require(final["video_packets_dropped"] == FRAME_COUNT - len(presented), "隐藏/恢复帧资源缺失或重复回收")
    require(final["decoder_name"] == "moonlight-h264-software", "恢复未使用目标真实解码器")
    require(summary["cleanup_completed"] and summary["hwnd_preserved"] and summary["stale_handle_rejected"],
            "恢复 sink 未完成 join/HWND/旧句柄检查")
    require(summary["cleanup_us"] == phases["destroyed"]["observed_us"] - phases["stop"]["observed_us"]
            and 0 <= summary["cleanup_us"] < 10000000, "恢复 stop/cleanup 未及时完成")
    require(phases["quiet"]["observed_us"] - phases["destroyed"]["observed_us"] >= 100000,
            "destroy 后缺少完整安静观察窗口")
    require(summary["events_after_destroy"] == event_count == phases["destroyed"]["event_count"], "destroy 后仍有迟到回调")
    return dict(submitted=FRAME_COUNT, decoded=len(decoded), presented=len(presented), dropped=final["video_packets_dropped"],
                first_restored_frame_index=first["frame_index"], restore_latency_us=summary["restore_latency_us"],
                idr_requests=len(requests), need_idr_returns=summary["need_idr_returns"])
