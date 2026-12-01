# SPDX-License-Identifier: AGPL-3.0-only
"""只读证据校验；本机可检查已有文件，不启动媒体程序。"""
import argparse
import hashlib
import json
from pathlib import Path
import struct
from reorder.verify import verify_reorder


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def smoke(root):
    for round_number in (1, 2):
        record = read(root / f"smoke-{round_number}.json")
        assert record["kind"] == "local_sink_regression"
        assert record["presented_frames"] >= 60 and record["first_frame_ms"] <= 10000
        assert record["hwnd_preserved"] and record["cleanup_completed"]
        assert record["audio_frames_played"] == 0 if record["muted"] else record["audio_frames_played"] >= 48000
        pictures = sorted(root.glob(f"render-{round_number}-*.bmp"))
        assert len(pictures) == 3, "缺少实际呈现目标读回"
        hashes = set()
        for picture in pictures:
            data = picture.read_bytes()
            assert data[:2] == b"BM" and len(data) > 1000
            offset = struct.unpack_from("<I", data, 10)[0]
            width, height = struct.unpack_from("<ii", data, 18)
            assert width > 0 and abs(height) > 0 and len(set(data[offset:])) > 16, "读回内容为空或纯色"
            hashes.add(hashlib.sha256(data).hexdigest())
        assert len(hashes) == 3, "不同时间/尺寸的呈现读回未变化"
    verify_reorder(root / "reorder")
    print("两轮 sink、真实 B 帧桥接与完整低延迟播放云端回归证据完整；真实 capture/network/input 另由 --roundtrip 验证")


def roundtrip(path):
    e = read(path)
    assert e["kind"] == "windows_media_roundtrip"
    assert e["route"] in ("quic", "tailnet")
    assert e["duration_seconds"] >= 30 and e["presented_frames"] >= 60 and e["first_frame_ms"] <= 10000
    assert e["second_connection_succeeded"] and e["cleanup_completed"]
    observed = read(path.parent / e["host_observation"])
    assert observed["kind"] == "os_input_observation"
    assert observed["nonce"] == e["nonce"] and observed["button_clicks"] >= 1
    assert observed["text"] == e["input_expected"]
    assert observed["keys_down"] == 0 and observed["buttons_down"] == 0
    assert e["render_readback_nonce"] == observed["nonce"]
    assert e["render_readback_text"] == e["input_expected"]
    assert e["audio_frames_played"] > 0 and e["audio_frames_captured"] > 0
    assert e["decoder_name"] and e["encoder_name"] and e["source_sha"] and e["lock_sha256"]
    for name, digest in e["artifacts"].items():
        artifact = (path.parent / name).resolve()
        assert artifact.is_relative_to(path.parent.resolve())
        assert hashlib.sha256(artifact.read_bytes()).hexdigest() == digest
    assert any(name.endswith((".bmp", ".png")) for name in e["artifacts"])
    print("真实 Windows 媒体往返证据字段和产物哈希通过")


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    group = p.add_mutually_exclusive_group(required=True)
    group.add_argument("--smoke", type=Path)
    group.add_argument("--roundtrip", type=Path)
    group.add_argument("--reorder", type=Path)
    args = p.parse_args()
    if args.smoke:
        smoke(args.smoke)
    elif args.reorder:
        verify_reorder(args.reorder)
    else:
        roundtrip(args.roundtrip)
