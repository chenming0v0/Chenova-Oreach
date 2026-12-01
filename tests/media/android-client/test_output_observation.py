#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""源码绑定的观察合同与确定性竞争模型；不运行 JVM、设备或媒体。"""
import copy
import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[3]
JAVA = ROOT / 'engine/client/android/java/io/github/chenming0v0/oreach/media/client'
NATIVE = ROOT / 'engine/client/android/native'


def block(source, start):
    start = source.index('{', start)
    depth = 1
    end = start + 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start + 1:end - 1], start, end


def method(source, name):
    match = re.search(r'\b(?:void|boolean|long|int|Snapshot|StreamOutputObservation.Snapshot)\s+' + name + r'\(', source)
    if not match:
        raise AssertionError('缺少源码方法: ' + name)
    return block(source, match.start())[0]


def expression(source, values):
    # 仅解释已定位的生产纯标量谓词/算式，禁止调用和属性访问。
    value = source.replace('&&', ' and ').replace('||', ' or ')
    value = re.sub(r'!(?!=)', ' not ', value).strip()
    if not re.fullmatch(r'[\w\s()+<>=!\-]+', value):
        raise AssertionError('未审查的源码表达式: ' + source)
    return eval(value, {'__builtins__': {}}, values)


class SourceContract:
    def __init__(self, renderer=None):
        self.renderer = renderer if renderer is not None else (JAVA / 'MoonlightRenderer.java').read_text(encoding='utf-8')
        self.output = (JAVA / 'StreamOutputObservation.java').read_text(encoding='utf-8')
        self.bridge = (JAVA / 'NativeBridge.java').read_text(encoding='utf-8')
        self.native = (NATIVE / 'client_android.cpp').read_text(encoding='utf-8')

    def validate(self):
        # 用屏蔽后的源码定位每个锁区间，确保所有嵌套和格式查询遵守锁序。
        masked = re.sub(r'//[^\n]*|/\*.*?\*/|"(?:\\.|[^"\\])*"',
                        lambda m: ' ' * len(m[0]), self.renderer, flags=re.S)
        locks = []
        for match in re.finditer(r'synchronized\s*\((\w+)\)', masked):
            _, start, end = block(masked, match.end())
            locks.append((match[1], start, end))
        for name, start, _ in locks:
            if name == 'recoveryMonitor':
                assert not any(n == 'stampsLock' and a < start < b for n, a, b in locks), '锁序反转'
        for match in re.finditer(r'StreamOutputObservation.readFormat\(|super.submitDecodeUnit\(', masked):
            assert not any(a < match.start() < b for _, a, b in locks), '阻塞调用仍持锁'
        current = method(self.renderer, 'current')
        for predicate in ['accepting', 'source == observedCodec', 'recoveries == observedRecoveries', 'surface.isValid()',
                          'source == MoonlightAccess.codec(this)', 'recoveries == MoonlightAccess.recoveries(this)']:
            assert predicate in current, predicate
        before = method(self.renderer, 'observeAndReport')
        report = method(self.renderer, 'queryAndReport')
        after = report.split('StreamOutputObservation.readFormat(rendered.codec)', 1)[1]
        callback = method(self.renderer, 'onRendered')
        guard = 'if (!current(rendered.codec, rendered.recoveries)) return;'
        assert guard in before and guard in after
        assert '!current(source, observedRecoveries)' in callback
        for caller in (before, callback):
            assert caller.index('output.beginQueryLocked()') < caller.index('queryAndReport(stamp, rendered)')
        assert callback.index('if (!output.beginQueryLocked()) { report(stamp, ns); return; }') < callback.index('rendered = new Rendered(')
        assert after.index(guard) < after.index('output.finishQueryLocked(')
        assert 'if (timestamp != before && current(submittedCodec, submittedRecoveries))' in self.renderer
        assert 'if (completed != null) observeAndReport(completed, rendered);' in self.renderer
        observe = method(self.renderer, 'observeCodec')
        for operation in ['decoderSerial = serialFor(codec, recoveries)', 'output.clearLocked()', 'stamps.clear()', 'earlyRenders.clear()']:
            assert operation in observe
        assert 'Math.max(1L, (long) recoveries - observedRecoveries)' in method(self.renderer, 'serialFor')
        assert 'codec.getOutputFormat()' in self.output and 'codec.getName()' in self.output
        for forbidden in ['initialWidth', 'initialHeight', 'configuredFormat', 'getInputFormat', 'getWidth()', 'getHeight()']:
            assert forbidden not in self.output
        assert 'now + 250_000_000L' in self.output
        assert 'format != null || querying' in self.output
        snapshot = method(self.renderer, 'observationSnapshot')
        for forbidden in ['observeCodec(', 'clearLocked(', 'finishQueryLocked(', 'setOnFrameRenderedListener', 'readFormat(']:
            assert forbidden not in snapshot
        getter = self.native.split('int32_t oreach_android_sinks_observation_v2(', 1)[1]
        assert getter.index('lookup(handle)') < getter.index('CallObjectMethod') < getter.index('output->written = json.size()')
        assert 'OREACH_MEDIA_STALE_HANDLE' in getter and 'OREACH_MEDIA_BUFFER_TOO_SMALL' in getter
        for forbidden in ['video_setup(', 'video_start(', 'video_submit(', 'owners.erase(', 'CallVoidMethod']:
            assert forbidden not in getter
        assert 'owner.use_count() != 2' in self.native
        jni = (NATIVE / 'decoder_jni.cpp').read_text(encoding='utf-8')
        assert '"streamObservation", "(JJJ)Ljava/lang/String;"' in jni
        assert 'static_cast<jlong>(packet->frame_index)' in jni
        assert 'static_cast<jlong>(packet->pts_us)' in jni
        assert 'packet->pts_us > INT64_MAX' in jni
        for name in ['owner', 'mediaId', 'wireMediaId', 'generation', 'frame']:
            assert f'Long.toUnsignedString({name})' in self.output
        statistics = self.bridge.split('private void statistics()', 1)[1].split('@Override public void needIdr()', 1)[0]
        assert 'observation' not in statistics.lower()
        return self

    def dimensions(self, values):
        if not {'width', 'height'} <= values.keys():
            return None
        dimensions = {k: values[k] for k in ('width', 'height')}
        if any(type(v) is not int for v in dimensions.values()):
            return None
        guards = re.findall(r'if \(([^\n]+)\) return Format.invalid\(\);', self.output)
        assert len(guards) == 2
        if expression(guards[0], dimensions):
            return 'invalid'
        crop = {'l': 'crop-left', 'r': 'crop-right', 't': 'crop-top', 'b': 'crop-bottom'}
        if not any(v in values for v in crop.values()):
            return dimensions['width'], dimensions['height'], dimensions['width'], dimensions['height']
        if not all(v in values for v in crop.values()):
            return None
        dimensions.update({k: values[v] for k, v in crop.items()})
        if any(type(v) is not int for v in dimensions.values()):
            return None
        if expression(guards[1], dimensions):
            return 'invalid'
        shape = re.findall(r'new Format\(width, height, ([^,]+), ([^,]+), implementation\)', self.output)[-1]
        return dimensions['width'], dimensions['height'], *(expression(e, dimensions) for e in shape)


class ObservationModel:
    """模型的锁阶段/拒绝条件由 SourceContract 绑定；不冒充执行生产 Java。"""
    def __init__(self, source):
        self.source = source
        self.codec = self.observed = 'codec-a'
        self.recoveries = self.observed_recoveries = 0
        self.serial = 1
        self.surface = self.accepting = self.alive = True
        self.proof = None
        self.stamps = {}
        self.early = {}
        self.submitting = False
        self.events = []
        self.readers = 0
        self.format_queries = 0

    def current(self, identity):
        return self.accepting and self.surface and identity == (self.codec, self.recoveries) == (self.observed, self.observed_recoveries)

    def recovery(self, replace=False):
        self.recoveries += 1
        if replace:
            self.codec += '-new'

    def observe(self):
        if (self.codec, self.recoveries) != (self.observed, self.observed_recoveries):
            self.serial += max(1, self.recoveries - self.observed_recoveries)
            self.observed, self.observed_recoveries = self.codec, self.recoveries
            self.proof = None
            self.stamps.clear()
            self.early.clear()

    def begin_submit(self):
        self.observe()
        self.submitting = True
        return self.observed, self.observed_recoveries

    def finish_submit(self, identity, timestamp, frame, pts):
        self.submitting = False
        early = None
        if self.current(identity):
            stamp = frame, pts
            early = self.early.pop(timestamp, None)
            if early is None:
                self.stamps[timestamp] = stamp
            else:
                early = identity, stamp, early
        self.early.clear()
        return early

    def rendered(self, identity, timestamp, ns):
        if not self.current(identity):
            return None
        stamp = self.stamps.pop(timestamp, None)
        if stamp is None:
            if self.submitting:
                self.early[timestamp] = ns
            return None
        return identity, stamp, ns

    def complete_query(self, ticket, values):
        identity, stamp, ns = ticket
        self.format_queries += 1
        result = self.source.dimensions(values) if values is not None else None
        if not self.current(identity):
            return
        self.events.extend([('decoded', *stamp), ('presented', *stamp)])
        if result == 'invalid':
            self.events.append(('failed',))
        elif result is not None and self.proof is None:
            self.proof = dict(frame=stamp[0], pts=stamp[1], ns=ns, dimensions=result)

    def snapshot(self):
        if not self.alive:
            raise LookupError('stale')
        same = self.current((self.observed, self.observed_recoveries))
        serial = self.serial if (self.codec, self.recoveries) == (self.observed, self.observed_recoveries) else self.serial + max(1, self.recoveries - self.observed_recoveries)
        return {'serial': serial, 'proof': copy.deepcopy(self.proof) if same else None}

    def buffer(self, capacity):
        data = json.dumps(self.snapshot(), sort_keys=True).encode()
        return ('too_small', len(data), None) if capacity < len(data) else ('ok', len(data), data)

    def destroy(self):
        if self.readers:
            return 'busy'
        self.alive = False
        return 'ok'


class OutputObservationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = SourceContract().validate()

    def ticket(self, model, timestamp=1, frame=(1 << 63) + 17, pts=(1 << 60) + 31):
        identity = model.begin_submit()
        model.finish_submit(identity, timestamp, frame, pts)
        return model.rendered(identity, timestamp, 9_000_000)

    def test_source_lock_query_and_jni_contract(self):
        self.source.validate()

    def test_source_mutations_reject_missing_revalidation_and_reversed_locks(self):
        for bad in [self.source.renderer.replace('if (!current(rendered.codec, rendered.recoveries)) return;', '', 2),
                    self.source.renderer.replace('synchronized (recoveryMonitor) {\n            synchronized (stampsLock)',
                                                 'synchronized (stampsLock) {\n            synchronized (recoveryMonitor)', 1)]:
            with self.assertRaises(AssertionError):
                SourceContract(bad).validate()

    def test_inclusive_crop_and_uncropped(self):
        self.assertEqual((1920, 1088, 1920, 1088), self.source.dimensions(dict(width=1920, height=1088)))
        self.assertEqual((1920, 1088, 1916, 1080), self.source.dimensions(
            {'width': 1920, 'height': 1088, 'crop-left': 2, 'crop-right': 1917, 'crop-top': 4, 'crop-bottom': 1083}))

    def test_missing_wrong_type_and_partial_crop_stay_pending(self):
        for value in [{}, {'width': 1280}, {'width': '1280', 'height': 720},
                      {'width': 1280, 'height': 720, 'crop-left': 0}]:
            self.assertIsNone(self.source.dimensions(value))

    def test_invalid_dimensions_and_crop_are_failure(self):
        base = {'width': 1280, 'height': 720, 'crop-left': 0, 'crop-right': 1279, 'crop-top': 0, 'crop-bottom': 719}
        for key, value in [('width', 0), ('height', -1), ('crop-left', -1), ('crop-right', 1280),
                           ('crop-top', -1), ('crop-bottom', 720), ('crop-left', 1280), ('crop-top', 720)]:
            self.assertEqual('invalid', self.source.dimensions(dict(base, **{key: value})))

    def test_format_query_racing_same_codec_recovery_is_discarded(self):
        model = ObservationModel(self.source)
        ticket = self.ticket(model)
        model.recovery()
        model.complete_query(ticket, dict(width=1280, height=720))
        self.assertEqual({'serial': 2, 'proof': None}, model.snapshot())
        self.assertEqual([], model.events)
        model.observe()
        model.complete_query(self.ticket(model, 2), dict(width=1280, height=720))
        self.assertIsNotNone(model.snapshot()['proof'])

    def test_replacement_and_stale_callback_cannot_repopulate(self):
        model = ObservationModel(self.source)
        old = self.ticket(model)
        model.recovery(replace=True)
        model.observe()
        model.complete_query(old, dict(width=1280, height=720))
        self.assertIsNone(model.snapshot()['proof'])
        self.assertIsNone(model.rendered(old[0], 1, 10))

    def test_recovery_clears_proof_before_another_submit(self):
        model = ObservationModel(self.source)
        model.complete_query(self.ticket(model), dict(width=1280, height=720))
        model.recovery()
        before = copy.deepcopy({k: v for k, v in model.__dict__.items() if k != 'source'})
        self.assertEqual({'serial': 2, 'proof': None}, model.snapshot())
        self.assertEqual(before, {k: v for k, v in model.__dict__.items() if k != 'source'})
        model.observe()
        self.assertEqual(2, model.serial)
        self.assertIsNone(model.proof)

    def test_surface_and_stop_between_query_and_commit(self):
        for field in ['surface', 'accepting']:
            model = ObservationModel(self.source)
            ticket = self.ticket(model)
            setattr(model, field, False)
            model.complete_query(ticket, dict(width=1280, height=720))
            self.assertIsNone(model.snapshot()['proof'])
            self.assertEqual([], model.events)

    def test_early_callback_requires_matching_stamp_and_generation(self):
        model = ObservationModel(self.source)
        identity = model.begin_submit()
        self.assertIsNone(model.rendered(identity, 3, 9000))
        ticket = model.finish_submit(identity, 3, (1 << 63) + 5, (1 << 60) + 7)
        model.complete_query(ticket, dict(width=1280, height=720))
        self.assertEqual((1 << 63) + 5, model.proof['frame'])
        identity = model.begin_submit()
        model.rendered(identity, 4, 10000)
        model.recovery()
        model.observe()
        self.assertIsNone(model.finish_submit(identity, 4, 99, 100))
        self.assertIsNone(model.proof)

    def test_old_same_codec_timestamp_cannot_match_new_submission(self):
        model = ObservationModel(self.source)
        identity = model.begin_submit()
        model.finish_submit(identity, 10, 101, 1001)
        model.recovery()
        model.observe()
        identity = model.begin_submit()
        # 同对象重启后迟到的旧监听回调只带旧timestamp，不能认领新帧。
        self.assertIsNone(model.rendered(identity, 10, 9000))
        self.assertIsNone(model.finish_submit(identity, 11, 102, 1002))
        self.assertIsNone(model.proof)
        self.assertEqual({}, model.early)
        ticket = model.rendered(identity, 11, 10000)
        model.complete_query(ticket, dict(width=1280, height=720))
        self.assertEqual(102, model.proof['frame'])
        upstream = (ROOT / 'engine/client/android/vendor/moonlight-android/app/src/main/java/com/limelight/binding/video/MediaCodecDecoderRenderer.java').read_text(encoding='utf-8')
        self.assertIn('if (timestampUs <= lastTimestampUs)', upstream)
        self.assertIn('timestampUs = lastTimestampUs + 1;', upstream)
        self.assertEqual(['timestampUs'], re.findall(r'lastTimestampUs\s*=\s*([^;]+);', upstream))

    def test_unrendered_input_and_statistics_do_not_create_proof(self):
        model = ObservationModel(self.source)
        identity = model.begin_submit()
        model.finish_submit(identity, 1, 10, 11)
        model.events.append(('statistics', 120, 120))
        self.assertIsNone(model.snapshot()['proof'])
        self.assertEqual(0, model.format_queries)

    def test_missing_format_retains_events_and_later_frame_can_prove(self):
        model = ObservationModel(self.source)
        model.complete_query(self.ticket(model), None)
        self.assertEqual(2, len(model.events))
        self.assertIsNone(model.proof)
        model.complete_query(self.ticket(model, 2), dict(width=1280, height=720))
        self.assertIsNotNone(model.proof)

    def test_buffer_retries_are_read_only_and_destroy_isolated(self):
        model = ObservationModel(self.source)
        model.complete_query(self.ticket(model), dict(width=1280, height=720))
        before = copy.deepcopy({k: v for k, v in model.__dict__.items() if k != 'source'})
        status, size, data = model.buffer(0)
        self.assertEqual(('too_small', None), (status, data))
        self.assertEqual('too_small', model.buffer(size - 1)[0])
        first = model.buffer(size)
        self.assertEqual(first, model.buffer(size))
        self.assertEqual(before, {k: v for k, v in model.__dict__.items() if k != 'source'})
        model.readers += 1
        self.assertEqual('busy', model.destroy())
        model.readers -= 1
        self.assertEqual('ok', model.destroy())
        with self.assertRaises(LookupError):
            model.buffer(size)
        other = ObservationModel(self.source)
        self.assertIsNone(other.snapshot()['proof'])


if __name__ == '__main__':
    unittest.main()
