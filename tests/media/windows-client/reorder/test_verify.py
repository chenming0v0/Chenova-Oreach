# SPDX-License-Identifier: AGPL-3.0-only
"""纯文本/JSON/内存反例；不生成、解码或运行任何本机媒体。"""
import copy
import io
import json
from pathlib import Path
import re
import struct
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from reorder.verify import (DECODED, PRESENTED, STATISTICS, INDEX_BASE, FPS,
                            identity_table, sections, check_events, verify_reorder, read_identity)
from reorder.verify_restore import check_restore, PHASES
import verify_evidence


def metadata(reordered=True):
    order = [0]
    for start in range(1, 48, 3):
        order.extend(range(start + 1, min(start + 3, 48)))
        order.append(start)
    if not reordered:
        order = list(range(48))
    packets = [dict(pos=str(i * 10), size="10", flags="K_" if i == 0 else "__") for i in range(48)]
    frames = [dict(pkt_pos=str(i * 10), pkt_size="10", pict_type="I" if i == 0 else "P" if not reordered or i % 3 == 1 else "B",
                   key_frame="1" if i == 0 else "0", width="640", height="360") for i in order]
    return packets, frames


def evidence(name):
    reordered = name == "bridge"
    packets, frames = metadata(reordered)
    units, order = identity_table(packets, frames, 480, reordered)
    submitted = 12 if name == "hidden" else 48
    decoded = order[:submitted - 1 if reordered else submitted]
    selected = [] if name == "hidden" else [i for i in decoded if name != "bridge" or units[i]["presentation_order"] % 2 == 0]
    media_id = {"bridge": 2981, "present": 2982, "hidden": 2983}[name]
    events = []
    for n in decoded:
        for kind in ([DECODED, PRESENTED] if n in selected else [DECODED]):
            events.append(dict(kind=kind, frame_index=units[n]["frame_index"], pts_us=units[n]["pts_us"],
                               monotonic_us=100 if kind == PRESENTED else 0, media_id=media_id, generation=1, payload=""))
    stats = dict(frames_received=submitted, frames_decoded=len(decoded), frames_presented=len(selected),
                 video_packets_dropped=submitted - len(selected), decoder_name="moonlight-h264-software")
    events.append(dict(kind=STATISTICS, frame_index=0, pts_us=0, monotonic_us=0, media_id=media_id,
                       generation=1, payload=json.dumps(stats)))
    summary = dict(submitted=submitted, decoded=len(decoded), presented=len(selected))
    if name == "bridge":
        held = next(i for i in decoded if i not in selected)
        summary.update(kind="real_ffmpeg_bridge_lifecycle", present_calls=2 * len(selected), held_index=INDEX_BASE + held,
                       dropped_before_last_unref=submitted - len(selected) - 1, dropped_after_last_unref=submitted - len(selected))
    else:
        summary.update(kind="windows_low_delay_sink", hidden=name == "hidden", idle_presented=len(selected), cleanup_us=100,
                       events_after_destroy=len(events), hwnd_preserved=True, stale_handle_rejected=True, cleanup_completed=True)
    return units, order, events, summary



def restore_evidence(mode="continuous"):
    """纯内存阶段模型；允许显式模拟真实请求、NEED_IDR 和在途帧中断。"""
    units, order, _, _ = evidence("present")
    records, phase, source, t, request_count = [], None, 0, 1000000, 0
    identity = dict(hwnd=100, owner=2**32 + 371, video_userdata=200, media_id=371, wire_media_id=371, generation=1)

    def append(record):
        nonlocal t
        t += 1000
        record.update(observed_us=t, media_id=371, wire_media_id=371, generation=1)
        if record["record"] != "event":
            record.update(identity, visible=phase not in ("hidden", "hidden_drained", "show_requested"))
            record.update(decoded=sum(r.get("kind") == DECODED for r in records),
                          presented=sum(r.get("kind") == PRESENTED for r in records),
                          event_count=sum(r["record"] == "event" for r in records))
        records.append(record)
        return record

    def event(kind, sequence=0, payload=""):
        return append(dict(record="event", kind=kind, frame_index=INDEX_BASE + sequence if kind in (DECODED, PRESENTED) else 0,
                           pts_us=2**33 + sequence * 1000000 // FPS if kind in (DECODED, PRESENTED) else 0,
                           monotonic_us=t + 1000 if kind == PRESENTED else 0, status=0, payload=payload))

    def mark(name):
        nonlocal phase
        phase = name
        return append(dict(record="phase", phase=name))

    def send(begin, end):
        nonlocal source, request_count
        for sequence in range(begin, end):
            if sequence == 24 and mode == "event":
                source = 0
            elif sequence == 25 and mode in ("need_idr", "in_flight"):
                source = 0
            unit = units[source]
            append(dict(record="submit", phase=phase, sequence=sequence, source_au=source,
                        frame_index=INDEX_BASE + sequence, pts_us=2**33 + sequence * 1000000 // FPS,
                        offset=unit["offset"], size=unit["size"], flags=int(unit["key"]), idr_requests=request_count))
            interrupted = sequence == 24 and mode in ("need_idr", "in_flight")
            if not interrupted:
                event(DECODED, sequence)
                if phase != "hidden":
                    event(PRESENTED, sequence)
            append(dict(record="submit_result", sequence=sequence, result=1 if interrupted and mode == "need_idr" else 0))
            if interrupted and mode == "in_flight":
                event(11)
                request_count += 1
            source += 1

    mark("visible"); send(0, 12)
    mark("hide_requested"); mark("hidden"); send(12, 24)
    mark("hidden_drained"); mark("show_requested")
    if mode == "event":
        event(11)
        request_count += 1
    restored = mark("restored"); send(24, 48)
    idle = mark("idle_begin"); mark("idle_end")
    stopping = mark("stop")
    final = dict(frames_received=48, frames_decoded=idle["decoded"], frames_presented=idle["presented"],
                 video_packets_dropped=48-idle["presented"], decoder_name="moonlight-h264-software")
    event(STATISTICS, payload=json.dumps(final))
    mark("cleaned"); destroyed = mark("destroyed")
    t += 100000
    quiet = mark("quiet")
    first = next(r for r in records if r.get("kind") == PRESENTED and r["frame_index"] >= INDEX_BASE + 24)
    summary = dict(kind="windows_same_sink_hidden_restore", submitted=48, decoded=quiet["decoded"], presented=quiet["presented"],
                   idle_presented=idle["presented"], cleanup_us=destroyed["observed_us"]-stopping["observed_us"],
                   events_after_destroy=destroyed["event_count"], idr_requests=request_count, need_idr_returns=int(mode == "need_idr"),
                   first_restored_frame_index=first["frame_index"], first_restored_pts_us=first["pts_us"],
                   first_restored_monotonic_us=first["monotonic_us"], restore_latency_us=first["monotonic_us"]-restored["observed_us"],
                   hwnd_preserved=True, stale_handle_rejected=True, cleanup_completed=True)
    return units, order, records, summary


def recount_restore(records, summary):
    """反例同步摘要和快照，避免仅因计数错配被拒绝而漏验阶段语义。"""
    decoded = presented = count = 0
    for record in records:
        if record["record"] == "event":
            count += 1
            decoded += record["kind"] == DECODED
            presented += record["kind"] == PRESENTED
            if record["kind"] == STATISTICS:
                final = json.loads(record["payload"])
                final.update(frames_decoded=decoded, frames_presented=presented, video_packets_dropped=48-presented)
                record["payload"] = json.dumps(final)
        else:
            record.update(decoded=decoded, presented=presented, event_count=count)
    summary.update(decoded=decoded, presented=presented, idle_presented=presented, events_after_destroy=count)


class ReorderEvidenceTests(unittest.TestCase):
    def test_three_scenarios(self):
        for name in ("bridge", "present", "hidden"):
            with self.subTest(name=name):
                check_events(*evidence(name), name)

    def test_old_fifo_identity_is_rejected(self):
        units, order, events, summary = evidence("bridge")
        cursor = 0
        for event in events:
            if event["kind"] == DECODED:
                event.update(frame_index=units[cursor]["frame_index"], pts_us=units[cursor]["pts_us"])
                cursor += 1
        with self.assertRaisesRegex(ValueError, "FIFO"):
            check_events(units, order, events, summary, "bridge")

    def test_no_b_frame_or_no_reorder_is_rejected(self):
        for mutate in ("no_b", "decode_order"):
            packets, frames = metadata()
            if mutate == "no_b":
                for frame in frames:
                    if frame["pict_type"] == "B":
                        frame["pict_type"] = "P"
            else:
                frames.sort(key=lambda f: int(f["pkt_pos"]))
            with self.subTest(mutate=mutate), self.assertRaises(ValueError):
                identity_table(packets, frames, 480)

    def test_b_frames_cannot_be_used_as_low_delay_sink_evidence(self):
        packets, frames = metadata()
        with self.assertRaisesRegex(ValueError, "不能含 B 帧"):
            identity_table(packets, frames, 480, False)
        units, order, events, summary = evidence("bridge")
        with self.assertRaisesRegex(ValueError, "码流合同"):
            check_events(units, order, events, summary, "present")

    def test_low_delay_evidence_cannot_replace_b_frame_regression(self):
        units, order, events, summary = evidence("present")
        with self.assertRaisesRegex(ValueError, "码流合同"):
            check_events(units, order, events, summary, "bridge")

    def test_low_delay_requires_every_decoded_frame(self):
        units, order, events, summary = evidence("hidden")
        events = [event for event in events if event["kind"] != DECODED or event["frame_index"] != units[11]["frame_index"]]
        with self.assertRaisesRegex(ValueError, "完整解码"):
            check_events(units, order, events, summary, "hidden")

    def test_untrustworthy_packet_provenance_is_rejected(self):
        for key, value in (("pkt_pos", "N/A"), ("pkt_pos", "0"), ("pkt_size", "9"), ("width", "800")):
            packets, frames = metadata()
            frames[1][key] = value
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                identity_table(packets, frames, 480)
        packets, frames = metadata()
        packets[1]["pos"] = "11"
        with self.assertRaises(ValueError):
            identity_table(packets, frames, 480)

    def test_64bit_truncation_and_wrong_pts_are_rejected(self):
        for field, value in (("frame_index", 100), ("pts_us", 0), ("pts_us", 2**33 + 1)):
            units, order, events, summary = evidence("present")
            events[0][field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                check_events(units, order, events, summary, "present")

    def test_duplicate_present_and_unreceived_frame_are_rejected(self):
        for kind in ("duplicate", "unknown"):
            units, order, events, summary = evidence("present")
            if kind == "duplicate":
                events.insert(2, copy.deepcopy(events[1]))
            else:
                events[1]["frame_index"] = units[order[1]]["frame_index"]
                events[1]["pts_us"] = units[order[1]]["pts_us"]
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                check_events(units, order, events, summary, "present")

    def test_missing_and_double_drops_are_rejected(self):
        for delta in (-1, 1):
            units, order, events, summary = evidence("hidden")
            final = json.loads(events[-1]["payload"])
            final["video_packets_dropped"] += delta
            events[-1]["payload"] = json.dumps(final)
            with self.subTest(delta=delta), self.assertRaises(ValueError):
                check_events(units, order, events, summary, "hidden")

    def test_early_last_reference_and_unexercised_duplicate_are_rejected(self):
        for field in ("dropped_before_last_unref", "present_calls", "held_index"):
            units, order, events, summary = evidence("bridge")
            summary[field] += 1
            with self.subTest(field=field), self.assertRaises(ValueError):
                check_events(units, order, events, summary, "bridge")

    def test_cleanup_and_late_callback_are_rejected(self):
        for field, value in (("cleanup_completed", False), ("cleanup_us", 10000000),
                             ("events_after_destroy", 0), ("hwnd_preserved", False), ("idle_presented", 0)):
            units, order, events, summary = evidence("present")
            summary[field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                check_events(units, order, events, summary, "present")

    def test_error_idr_and_foreign_context_are_rejected(self):
        for field, value in (("kind", 9), ("kind", 11), ("media_id", 2983), ("generation", 2)):
            units, order, events, summary = evidence("present")
            events[0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                check_events(units, order, events, summary, "present")

    def test_stream_probe_reads_frames_for_reference_count(self):
        fixture = Path(__file__).with_name("fixture.cpp").read_text(encoding="utf-8")
        calls = re.findall(r'cloud_process\(tools / "ffprobe\.exe", \{(.*?)\},\s*output, output / "([^"]+)"',
                           fixture, re.S)
        probes = [re.findall(r'L"([^"]*)"', args) for args, output in calls if output == "stream.txt"]
        self.assertEqual(len(probes), 1)
        args = probes[0]
        self.assertIn("-show_streams", args)
        # 固定 FFmpeg 946fcce 的 refs 只在 do_read_frames 为真时输出；show_entries 不开启读取。
        self.assertTrue(set(args) & {"-show_frames", "-count_frames", "-analyze_frames"},
                        "stream 探测必须读取真实帧，否则固定 ffprobe 不输出 refs")

    def test_full_reader_in_memory_requires_every_scenario(self):
        def text(records, section):
            return "\n".join(f"[{section}]\n" + "\n".join(f"{k}={v}" for k, v in row.items()) + f"\n[/{section}]" for row in records)
        files, bitstreams = {}, {}
        for reordered in (True, False):
            prefix = "" if reordered else "low-delay/"
            packets, frames = metadata(reordered)
            units, _ = identity_table(packets, frames, 480, reordered)
            files[prefix + "packets.txt"] = text(packets, "PACKET")
            files[prefix + "frames.txt"] = text(frames, "FRAME")
            files[prefix + "stream.txt"] = text([dict(codec_name="h264", width="640", height="360",
                                                       refs="3" if reordered else "1",
                                                       has_b_frames="1" if reordered else "0")], "STREAM")
            contract = "h264-bframe-identity" if reordered else "moonlight-h264-low-delay"
            files[prefix + "input.json"] = json.dumps(dict(kind="ffprobe_au_identity", stream_contract=contract, fps=FPS, units=units))
            # 字节只存在于内存，用于边界读取测试，不是可解码媒体。
            bitstreams[prefix + "fixture.h264"] = (b"\x00\x00\x01" + b"x" * 7) * 48
        for name in ("bridge", "present", "hidden"):
            _, _, events, summary = evidence(name)
            prefix = "" if name == "bridge" else "low-delay/"
            files[f"{prefix}{name}.json"] = json.dumps(summary)
            files[f"{prefix}{name}-events.jsonl"] = "\n".join(map(json.dumps, events))
        _, _, records, summary = restore_evidence()
        files["low-delay/restore.json"] = json.dumps(summary)
        files["low-delay/restore-events.jsonl"] = "\n".join(map(json.dumps, records))
        with patch.object(Path, "read_text", lambda path, **kwargs: files[path.relative_to("memory").as_posix()]), \
             patch.object(Path, "read_bytes", lambda path: bitstreams[path.relative_to("memory").as_posix()]), \
             patch("sys.stdout", new_callable=io.StringIO):
            result = verify_reorder(Path("memory"))
            self.assertEqual(result["hidden"]["dropped"], 12)
            for mapping in (files, bitstreams):
                for key in tuple(mapping):
                    saved = mapping.pop(key)
                    with self.subTest(missing=key), self.assertRaises(KeyError):
                        verify_reorder(Path("memory"))
                    mapping[key] = saved
            for key, old, new, message in (
                ("low-delay/stream.txt", "refs=1", "refs=3", "单参考帧"),
                ("low-delay/stream.txt", "has_b_frames=0", "has_b_frames=1", "单参考帧"),
                ("stream.txt", "has_b_frames=1", "has_b_frames=0", "真实 B 帧"),
                ("low-delay/input.json", "moonlight-h264-low-delay", "h264-bframe-identity", "码流合同"),
            ):
                saved = files[key]
                files[key] = saved.replace(old, new)
                with self.subTest(key=key, value=new), self.assertRaisesRegex(ValueError, message):
                    verify_reorder(Path("memory"))
                files[key] = saved
            files["low-delay/stream.txt"] = files["low-delay/stream.txt"].replace("refs=1\n", "")
            with self.assertRaisesRegex(KeyError, "refs"):
                verify_reorder(Path("memory"))

    def test_existing_smoke_entry_requires_reorder_evidence(self):
        record = dict(kind="local_sink_regression", presented_frames=60, first_frame_ms=100,
                      hwnd_preserved=True, cleanup_completed=True, muted=True, audio_frames_played=0)
        def bitmap(n):
            data = bytearray(54) + bytearray(range(256)) * 4 + bytes([n])
            data[:2] = b"BM"
            struct.pack_into("<I", data, 10, 54)
            struct.pack_into("<ii", data, 18, 16, 16)
            return bytes(data)
        with patch.object(verify_evidence, "read", return_value=record), \
             patch.object(Path, "glob", return_value=[Path(f"memory-{i}.bmp") for i in range(3)]), \
             patch.object(Path, "read_bytes", lambda path: bitmap(int(path.stem[-1]))), \
             patch.object(verify_evidence, "verify_reorder", side_effect=ValueError("missing reorder")) as gate:
            with self.assertRaisesRegex(ValueError, "missing reorder"):
                verify_evidence.smoke(Path("memory"))
            gate.assert_called_once_with(Path("memory/reorder"))


    def test_restore_continuous_and_requested_real_idr(self):
        for mode in ("continuous", "event", "need_idr", "in_flight"):
            with self.subTest(mode=mode):
                result = check_restore(*restore_evidence(mode))
                self.assertGreaterEqual(result["first_restored_frame_index"], INDEX_BASE + 24)
                self.assertEqual(result["submitted"], 48)
                self.assertEqual(result["dropped"], 13 if mode in ("need_idr", "in_flight") else 12)

    def test_restore_requires_all_phase_boundaries(self):
        for phase in PHASES:
            units, order, records, summary = restore_evidence()
            records = [r for r in records if r.get("phase") != phase or r["record"] != "phase"]
            with self.subTest(phase=phase), self.assertRaises(ValueError):
                check_restore(units, order, records, summary)

    def test_restore_rejects_recreated_sink_and_foreign_context(self):
        for key in ("hwnd", "owner", "video_userdata", "media_id", "wire_media_id", "generation"):
            units, order, records, summary = restore_evidence()
            next(r for r in records if r.get("phase") == "restored")[key] += 1
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "偷换"):
                check_restore(units, order, records, summary)
        for key in ("media_id", "wire_media_id", "generation"):
            units, order, records, summary = restore_evidence()
            next(r for r in records if r.get("kind") == PRESENTED and r["frame_index"] == INDEX_BASE + 24)[key] += 1
            with self.subTest(event_key=key), self.assertRaisesRegex(ValueError, "context"):
                check_restore(units, order, records, summary)

    def test_restore_rejects_hidden_present_with_consistent_counts(self):
        units, order, records, summary = restore_evidence()
        position = next(i for i, r in enumerate(records) if r.get("kind") == DECODED and r["frame_index"] == INDEX_BASE + 12)
        extra = dict(records[position], kind=PRESENTED, observed_us=records[position]["observed_us"] + 1,
                     monotonic_us=records[position]["observed_us"] + 1)
        records.insert(position + 1, extra)
        recount_restore(records, summary)
        with self.assertRaisesRegex(ValueError, "隐藏阶段新增 Present"):
            check_restore(units, order, records, summary)

    def test_restore_requires_fresh_present_despite_old_idle_count(self):
        units, order, records, summary = restore_evidence()
        records = [r for r in records if not (r.get("kind") == PRESENTED and r["frame_index"] >= INDEX_BASE + 24)]
        recount_restore(records, summary)
        old = next(r for r in records if r.get("kind") == PRESENTED)
        summary.update(first_restored_frame_index=old["frame_index"], first_restored_pts_us=old["pts_us"],
                       first_restored_monotonic_us=old["monotonic_us"])
        with self.assertRaisesRegex(ValueError, "没有新提交帧"):
            check_restore(units, order, records, summary)

    def test_show_transition_old_frame_does_not_establish_recovery(self):
        units, order, records, summary = restore_evidence()
        position = next(i for i, r in enumerate(records) if r.get("phase") == "restored")
        hidden = next(r for r in records if r.get("kind") == DECODED and r["frame_index"] == INDEX_BASE + 23)
        old = dict(hidden, kind=PRESENTED, observed_us=records[position]["observed_us"]-1,
                   monotonic_us=records[position]["observed_us"]-1)
        records.insert(position, old)
        recount_restore(records, summary)
        self.assertEqual(check_restore(units, order, records, summary)["first_restored_frame_index"], INDEX_BASE + 24)
        records = [r for r in records if not (r.get("kind") == PRESENTED and r["frame_index"] >= INDEX_BASE + 24)]
        recount_restore(records, summary)
        with self.assertRaisesRegex(ValueError, "没有新提交帧"):
            check_restore(units, order, records, summary)

    def test_restore_rejects_wrong_pts_truncation_and_clock(self):
        for kind, field, value in (("submit", "frame_index", 124), ("submit", "pts_us", 0),
                                   ("event", "pts_us", 1), ("event", "monotonic_us", 1), ("event", "observed_us", 1)):
            units, order, records, summary = restore_evidence()
            record = next(r for r in records if r["record"] == kind and r.get("frame_index") == INDEX_BASE + 24
                          and (kind != "event" or r["kind"] == PRESENTED))
            record[field] = value
            with self.subTest(kind=kind, field=field), self.assertRaises(ValueError):
                check_restore(units, order, records, summary)

    def test_restore_idr_preserves_source_au_flags_and_requests(self):
        for field, value in (("source_au", 24), ("flags", 0), ("offset", 7), ("size", 9), ("idr_requests", 2)):
            units, order, records, summary = restore_evidence("event")
            next(r for r in records if r["record"] == "submit" and r["sequence"] == 24)[field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                check_restore(units, order, records, summary)
        units, order, records, summary = restore_evidence()
        next(r for r in records if r["record"] == "submit" and r["sequence"] == 24).update(source_au=0, offset=0, flags=1)
        with self.assertRaisesRegex(ValueError, "无请求重放 IDR"):
            check_restore(units, order, records, summary)

    def test_restore_rejects_unrecovered_idr_at_end(self):
        units, order, records, summary = restore_evidence()
        position = next(i for i, r in enumerate(records) if r.get("phase") == "idle_begin")
        request = dict(record="event", kind=11, frame_index=0, pts_us=0, monotonic_us=0, status=0, payload="",
                       media_id=371, wire_media_id=371, generation=1, observed_us=records[position]["observed_us"]-1)
        records.insert(position, request)
        summary["idr_requests"] = 1
        recount_restore(records, summary)
        with self.assertRaisesRegex(ValueError, "IDR 请求后"):
            check_restore(units, order, records, summary)

    def test_restore_requires_final_reclamation(self):
        for mutation in ("missing_stats", "wrong_dropped", "early_stats", "missing_decode"):
            units, order, records, summary = restore_evidence()
            position = next(i for i, r in enumerate(records) if r.get("kind") == STATISTICS)
            if mutation == "missing_stats":
                records.pop(position)
                recount_restore(records, summary)
            elif mutation == "wrong_dropped":
                final = json.loads(records[position]["payload"])
                final["video_packets_dropped"] -= 1
                records[position]["payload"] = json.dumps(final)
            elif mutation == "early_stats":
                record = records.pop(position)
                position = next(i for i, r in enumerate(records) if r.get("phase") == "stop")
                record["observed_us"] = records[position]["observed_us"]-1
                records.insert(position, record)
                recount_restore(records, summary)
            else:
                records = [r for r in records if not (r.get("kind") in (DECODED, PRESENTED) and r["frame_index"] == INDEX_BASE + 47)]
                recount_restore(records, summary)
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                check_restore(units, order, records, summary)

    def test_restore_rejects_cleanup_failure_late_callback_and_old_first_frame(self):
        for field, value in (("cleanup_completed", False), ("hwnd_preserved", False), ("stale_handle_rejected", False),
                             ("events_after_destroy", 0), ("cleanup_us", 10000000), ("restore_latency_us", 0),
                             ("first_restored_frame_index", INDEX_BASE)):
            units, order, records, summary = restore_evidence()
            summary[field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                check_restore(units, order, records, summary)
        units, order, records, summary = restore_evidence()
        event = next(r for r in records if r.get("kind") == STATISTICS).copy()
        event["observed_us"] = records[-1]["observed_us"]+1
        records.append(event)
        with self.assertRaisesRegex(ValueError, "join 后仍有回调"):
            check_restore(units, order, records, summary)

    def test_ffprobe_sections_accept_side_data_and_reject_truncation(self):
        text = "[FRAME]\npkt_pos=0\n[SIDE_DATA]\nside_data_type=SEI\n[/SIDE_DATA]\n[/FRAME]\n"
        self.assertEqual(sections(text, "FRAME")[0]["pkt_pos"], "0")
        with self.assertRaises(ValueError):
            sections(text.removesuffix("[/FRAME]\n"), "FRAME")


if __name__ == "__main__":
    unittest.main()
