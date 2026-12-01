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

    def test_ffprobe_sections_accept_side_data_and_reject_truncation(self):
        text = "[FRAME]\npkt_pos=0\n[SIDE_DATA]\nside_data_type=SEI\n[/SIDE_DATA]\n[/FRAME]\n"
        self.assertEqual(sections(text, "FRAME")[0]["pkt_pos"], "0")
        with self.assertRaises(ValueError):
            sections(text.removesuffix("[/FRAME]\n"), "FRAME")


if __name__ == "__main__":
    unittest.main()
