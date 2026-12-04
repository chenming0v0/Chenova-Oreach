# SPDX-License-Identifier: AGPL-3.0-only
"""407 的纯 Python 字段/身份/生命周期模型与生产源码绑定；不加载 DLL 或运行媒体。"""
from copy import deepcopy
from dataclasses import dataclass
import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[3]
NATIVE = ROOT / "engine/client/windows/native"
SYMBOL = "oreach_windows_sinks_observation_v2"


@dataclass
class Tag:
    sink: int
    serial: int
    index: int
    pts: int
    accepted: bool = True
    decoded: dict | None = None


class ObservationModel:
    """独立期望模型：生产 tag -> receive 证据 -> 同 tag 成功呈现。"""
    def __init__(self, owner=12):
        self.owner = owner
        self.context = dict(media_id=42, wire_media_id=77, generation=1)
        self.serial = 1
        self.active = False
        self.started = False
        self.destroyed = False
        self.invalid = False
        self.decoded = self.present = None

    def begin(self):
        self.serial += int(self.started)
        self.started = self.active = True
        self.clear()

    def clear(self):
        self.invalid = False
        self.decoded = self.present = None

    def reset(self, active=True):
        self.serial += 1
        self.active = active
        self.clear()

    def stop(self):
        self.active = False
        self.clear()

    def tag(self, index=(1 << 48) + 3, pts=(1 << 57) + 100000):
        return Tag(self.owner, self.serial, index, pts)

    def accepts(self, tag):
        return (tag is not None and self.active and not self.invalid and tag.accepted
                and (tag.sink, tag.serial) == (self.owner, self.serial))

    def receive(self, tag, size=(1280, 736), crop=(0, 0, 0, 16), rc=0, implementation="moonlight-h264-software"):
        if rc != 0 or not self.accepts(tag):
            return
        width, height = size
        left, right, top, bottom = crop
        if min(width, height) <= 0 or min(crop) < 0 or left + right >= width or top + bottom >= height:
            self.clear()
            self.invalid = True
            return
        tag.decoded = dict(source="avcodec_receive_frame", frame_index=tag.index, pts_us=tag.pts,
                           coded_width=width, coded_height=height, visible_width=width-left-right,
                           visible_height=height-top-bottom, implementation=implementation)
        if self.present is None:
            self.decoded = deepcopy(tag.decoded)

    def rendered(self, tag, now=9090000, success=True, visible=True):
        if not success or not visible or not self.accepts(tag) or tag.decoded is None or self.present:
            return
        self.decoded = deepcopy(tag.decoded)
        self.present = dict(frame_index=tag.index, pts_us=tag.pts, monotonic_us=now)

    def read(self, owner=None, capacity=None):
        if self.destroyed or owner not in (None, self.owner):
            return -7, 0, None
        if self.invalid:
            return -12, 0, None
        value = dict(schema_version=2, owner=self.owner, native_context=self.context,
                     decoder_serial=self.serial, decoder=self.decoded, first_presented=self.present)
        raw = json.dumps(value, separators=(",", ":")).encode()
        if capacity is not None and capacity < len(raw):
            return -1, len(raw), None
        return 0, len(raw), raw

    def value(self):
        return json.loads(self.read()[2])


def function(text, signature, next_signature):
    return text.split(signature, 1)[1].split(next_signature, 1)[0]


def verify_sources(files=None):
    files = files or {p.name: p.read_text(encoding="utf-8") for p in NATIVE.glob("*") if p.is_file()}
    bridge, state = files["moonlight_bridge.cpp"], files["stream_observation.h"]
    video, media = files["moonlight_video.cpp"], files["media_windows.cpp"]
    receive = function(bridge, "int observed_receive_frame(", "\n}\n}")
    assert receive.index("avcodec_receive_frame(context,frame)") < receive.index("if(rc==0)") < receive.index("bridge->decoded(frame)")
    decoded = function(bridge, "void MoonlightBridge::decoded(", "void MoonlightBridge::presented(")
    assert decoded.index("frame->opaque_ref->size<sizeof(FrameTag)") < decoded.index("tag->accepted.load") < decoded.index("observation_.decoded")
    assert "record.index,record.pts,decoder_name_" in decoded
    assert 'events_.failure(-12,"decoder_unavailable","decode"' in decoded
    send = function(bridge, "int MoonlightBridge::send(", "void MoonlightBridge::decoded(")
    assert "if(!submitting)return avcodec_send_packet(context,packet)" in send
    assert "FrameTag(submitting->record,observation_.identity())" in send
    assert send.index("int rc=avcodec_send_packet") < send.index("tag->accepted.store(true")
    assert "mutable_packet->opaque_ref=previous" in send and "av_buffer_unref(&tagged)" in send
    assert 'context->codec->name+(context->hw_device_ctx?"-hardware":"-software")' in bridge
    present = function(bridge, "void MoonlightBridge::presented(", "void MoonlightBridge::released(")
    assert present.index("tag->accepted.load") < present.index("observation_.presented(tag->observation,last_presented_)")
    assert "frame.sink_instance==instance_" in state and "frame.decoder_serial==value_.decoder_serial" in state
    assert "active_ && !value_.invalid_dimensions" in state
    assert "frame.width<=0 || frame.height<=0" in state
    for axis, first, second in (("width", "left", "right"), ("height", "top", "bottom")):
        assert f"frame.crop_{first}>=size_t(frame.{axis})" in state
        assert f"frame.crop_{second}>=size_t(frame.{axis})-frame.crop_{first}" in state
        assert f"int(size_t(frame.{axis})-frame.crop_{first}-frame.crop_{second})" in state
    assert "clear();value_.invalid_dimensions=true;return false" in state
    assert 'require(!value.invalid_dimensions,-12,10,' in state
    assert "if(!value_.first_presented)value_.decoder=tag.decoded" in state
    assert "if(!accepts(tag) || !tag.decoded || value_.first_presented)return" in state
    assert "value_.decoder=tag.decoded;" in state
    assert "PresentedOutput{tag.decoded->frame_index,tag.decoded->pts_us,now}" in state
    assert "if(started_)++value_.decoder_serial" in state
    assert "++value_.decoder_serial;active_=active;clear()" in state
    assert "observation_.reset(!stopped_)" in bridge and "stopped_=true;observation_.stop()" in bridge
    assert "bridge_->suspendObservation();\n                decoder.reset();bridge_->resetDecoder()" in video
    assert "std::make_unique<MoonlightBridge>(events_,counters_,&observation_)" in video
    assert "StreamObservation observation_;" in files["moonlight_video.h"]
    getter = function(media, f"EXPORT {SYMBOL}(", "EXPORT oreach_media_windows_sinks_capabilities_v1(")
    assert "std::lock_guard lock(owners_mutex)" in getter and "lookup(owner)" in getter
    assert "context = o.context; snapshot = o.video.observation();\n        }" in getter
    assert "output(output_json, observation_json(owner, context, snapshot))" in getter
    assert not re.search(r"capabilities\(|probe|\.setup\(|\.begin\(|\.reset\(", getter)
    assert "std::lock_guard lock(mutex_);return value_;" in state
    assert not re.search(r"format_|counters_|SDL_|\b(?:window|hwnd)\b|capabilities\(", state)
    observer = files["moonlight_observer.cpp"]
    assert "bridge && frame && !draw_failed && visible())bridge->presented(frame)" in observer
    assert "if(result!=S_OK || !visible())return" in observer
    exports = set(re.findall(r"EXPORT\s+(oreach_\w+)\(", media))
    manifest = json.loads((NATIVE.parent / "sources.json").read_text(encoding="utf-8"))
    assert exports == set(manifest["exports"]) | {SYMBOL}
    assert SYMBOL in files["windows_control.h"]
    return exports


class StreamObservationTest(unittest.TestCase):
    def setUp(self):
        self.model = ObservationModel()
        self.model.begin()

    def test_idle_and_initialization_sample_are_null(self):
        idle = ObservationModel().value()
        self.assertIsNone(idle["decoder"])
        self.model.receive(None)
        self.model.rendered(None)
        self.assertIsNone(self.model.value()["first_presented"])
        self.assertIsNone(self.model.value()["decoder"])

    def test_receive_failure_and_unaccepted_packet_are_ignored(self):
        tag = self.model.tag()
        self.model.receive(tag, rc=-11)
        tag.accepted = False
        self.model.receive(tag)
        self.model.rendered(tag)
        self.assertIsNone(self.model.value()["decoder"])

    def test_coded_and_visible_dimensions_come_from_actual_crop(self):
        tag = self.model.tag()
        self.model.receive(tag, size=(1296, 736), crop=(4, 12, 8, 8))
        d = self.model.value()["decoder"]
        self.assertEqual((d["coded_width"], d["coded_height"], d["visible_width"], d["visible_height"]), (1296, 736, 1280, 720))
        self.assertIsNone(self.model.value()["first_presented"])

    def test_invalid_dimensions_revoke_prior_proof_and_report_failure(self):
        for size, crop in [((0, 720), (0, 0, 0, 0)), ((1280, 720), (-1, 0, 0, 0)),
                           ((1280, 720), (1280, 0, 0, 0)), ((1280, 720), (1, 1279, 0, 0)),
                           ((1280, 720), (0, 0, (1 << 64)-1, 1))]:
            with self.subTest(size=size, crop=crop):
                self.setUp()
                tag = self.model.tag()
                self.model.receive(tag)
                self.model.rendered(tag)
                self.model.receive(self.model.tag(10), size, crop)
                self.assertEqual(self.model.read()[0], -12)
                self.assertIsNone(self.model.present)
                self.model.reset()
                self.assertIsNone(self.model.value()["decoder"])

    def test_present_uses_same_frame_after_decoder_runs_ahead(self):
        first, later = self.model.tag(), self.model.tag(900, 40000)
        self.model.receive(first)
        self.model.receive(later)
        self.model.rendered(first)
        value = self.model.value()
        self.assertEqual(value["decoder"]["frame_index"], first.index)
        self.assertEqual(value["decoder"]["pts_us"], value["first_presented"]["pts_us"])
        before = self.model.read()
        self.model.rendered(later)
        self.model.receive(later)
        self.assertEqual(before, self.model.read())

    def test_present_without_receive_or_success_is_not_evidence(self):
        tag = self.model.tag()
        self.model.rendered(tag)
        self.model.receive(tag)
        self.model.rendered(tag, success=False)
        self.model.rendered(tag, visible=False)
        self.assertIsNone(self.model.value()["first_presented"])

    def test_full_uint64_identity_and_json_shape(self):
        tag = self.model.tag((1 << 64)-2, (1 << 64)-3)
        self.model.receive(tag, implementation='moonlight-h264-"software"')
        self.model.rendered(tag)
        value = self.model.value()
        self.assertEqual(set(value), {"schema_version", "owner", "native_context", "decoder_serial", "decoder", "first_presented"})
        self.assertEqual(value["native_context"], dict(media_id=42, wire_media_id=77, generation=1))
        self.assertEqual(value["decoder"]["frame_index"], tag.index)
        self.assertEqual(value["first_presented"]["pts_us"], tag.pts)
        self.assertEqual(value["decoder"]["source"], "avcodec_receive_frame")
        self.assertEqual(value["decoder"]["implementation"], 'moonlight-h264-"software"')

    def test_recovery_rejects_old_serial_and_reused_frame_identity(self):
        old = self.model.tag()
        self.model.receive(old)
        self.model.reset()
        self.model.rendered(old)
        self.model.receive(old)
        self.assertIsNone(self.model.value()["decoder"])
        new = self.model.tag(old.index, old.pts)
        self.model.receive(new)
        self.model.rendered(new)
        self.assertEqual(self.model.value()["decoder_serial"], old.serial+1)
        self.assertIsNotNone(self.model.value()["first_presented"])

    def test_recovery_blocks_callbacks_before_join_and_reopens_after_join(self):
        old = self.model.tag()
        self.model.receive(old)
        self.model.stop()
        self.model.receive(old)
        self.model.rendered(old)
        self.assertIsNone(self.model.value()["decoder"])
        self.model.reset()
        self.model.rendered(old)
        current = self.model.tag()
        self.model.receive(current)
        self.model.rendered(current)
        self.assertEqual(self.model.value()["decoder_serial"], old.serial+1)
        self.assertIsNotNone(self.model.value()["first_presented"])

    def test_other_sink_callback_is_ignored(self):
        other = ObservationModel(13)
        other.begin()
        tag = other.tag()
        other.receive(tag)
        self.model.receive(tag)
        self.model.rendered(tag)
        self.assertIsNone(self.model.value()["decoder"])

    def test_stop_clears_proof_and_ignores_late_callback(self):
        tag = self.model.tag()
        self.model.receive(tag)
        self.model.rendered(tag)
        self.model.stop()
        self.model.receive(tag)
        self.model.rendered(tag)
        self.assertIsNone(self.model.value()["decoder"])
        self.assertIsNone(self.model.value()["first_presented"])

    def test_same_sink_setup_does_not_reuse_serial(self):
        tag = self.model.tag()
        self.model.receive(tag)
        self.model.stop()
        self.model.begin()
        self.model.receive(tag)
        self.assertGreater(self.model.value()["decoder_serial"], tag.serial)
        self.assertIsNone(self.model.value()["decoder"])

    def test_two_pass_buffer_has_no_observation_side_effect(self):
        for populated in (False, True):
            if populated:
                tag = self.model.tag()
                self.model.receive(tag)
                self.model.rendered(tag)
            before = deepcopy(vars(self.model))
            rc, size, raw = self.model.read(capacity=0)
            self.assertEqual((rc, raw), (-1, None))
            self.assertEqual(self.model.read(capacity=size-1)[0], -1)
            self.assertEqual(self.model.read(capacity=size)[1], size)
            self.assertEqual(vars(self.model), before)

    def test_destroy_and_missing_owner_return_stale_handle(self):
        self.assertEqual(self.model.read(owner=0)[0], -7)
        self.assertEqual(self.model.read(owner=13)[0], -7)
        self.model.destroyed = True
        self.assertEqual(self.model.read()[0], -7)

    def test_real_source_bindings(self):
        verify_sources()


if __name__ == "__main__":
    unittest.main()
