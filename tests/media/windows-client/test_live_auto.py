# SPDX-License-Identifier: AGPL-3.0-only
"""纯Python文件/内存回归；mock C DLL与窗口，禁止加载DLL或执行媒体。"""
import ast
import copy
import ctypes as C
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[3]
sys.path[:0] = [str(ROOT / 'tests/media/protocol'), str(ROOT / 'scripts/media')]
import native_client as native
import live_sinks
import live_auto_evidence as evidence
import cloud_interactive

IDENTITY = dict(source_sha='a' * 40, run_id='383', run_attempt='1')
ENV_IDENTITY = dict(GITHUB_SHA=IDENTITY['source_sha'], GITHUB_RUN_ID='383', GITHUB_RUN_ATTEMPT='1')


class Clock:
    def __init__(self):
        self.now = 1_000_000_000

    def monotonic_ns(self):
        self.now += 1_000_000
        return self.now

    def sleep(self, seconds):
        self.now += int(seconds * 1e9)


class Function:
    def __init__(self, call):
        self.call = call

    def __call__(self, *args):
        return self.call(*args)


class Window:
    def __init__(self, _):
        self.hwnd = 1001

    def close(self):
        return dict(thread_joined=True, hwnd_alive=False)


class Dll:
    def __init__(self, clock):
        self.clock, self.calls, self.owner = clock, [], 0
        self.options_rc, self.destroy_rc = 0, 0
        for name, call in [('oreach_media_windows_sinks_create_v1', self.create),
                           ('oreach_windows_sinks_options_v1', self.options),
                           ('oreach_windows_sinks_set_volume_v1', self.volume),
                           ('oreach_media_windows_sinks_destroy_v1', self.destroy),
                           ('oreach_windows_sinks_readback_v1', lambda *_: 0)]:
            setattr(self, name, Function(call))

    def create(self, binding, context, events, handle, video, audio, error):
        self.owner += 1
        self.context = native.Context.from_buffer_copy(C.cast(context, C.POINTER(native.Context)).contents)
        self.events = native.Events.from_buffer_copy(C.cast(events, C.POINTER(native.Events)).contents)
        self.native_binding = live_sinks.Binding.from_buffer_copy(C.cast(binding, C.POINTER(live_sinks.Binding)).contents)
        C.cast(handle, C.POINTER(native.U64)).contents.value = self.owner
        return 0

    def options(self, *args):
        self.calls.append(('options', args))
        return self.options_rc

    def volume(self, *args):
        self.calls.append(('volume', args))
        return 0

    def destroy(self, handle, error):
        self.calls.append(('destroy', (handle.value, error)))
        return self.destroy_rc

    def emit(self, kind, index=0, pts=0, payload=None, value=0, context=None, status=0):
        raw, data = native.data(json.dumps(payload).encode() if payload is not None else b'')
        event = native.Event(context=context or self.context, kind=kind, status=status,
                             frame_index=index, pts_us=pts, value=value, payload=data,
                             monotonic_us=self.clock.now // 1000 if kind in (6, 7) else 0)
        self.events.on_event(None, C.pointer(event))
        # 回调返回后销毁原始内存；持久证据必须是已经复制的数值和payload。
        event.frame_index = 0
        if len(raw):
            C.memset(raw, 0, len(raw))


class Client:
    def __init__(self, handle, dll):
        self.handle, self.dll = handle, dll
        self.calls = []
        self.final = None

    def call(self, name, handle):
        self.calls.append((name, handle))
        return 0

    def close(self):
        self.dll.emit(8, payload=self.final)
        self.handle = 0


class AutoTest(unittest.TestCase):
    def setUp(self):
        directory = os.environ.get('OREACH_PYTHON_TEST_TMP')
        self.temp = tempfile.TemporaryDirectory(prefix='live-auto-model-', dir=directory)
        self.addCleanup(self.temp.cleanup)
        self.output = Path(self.temp.name)
        self.clock = Clock()
        self.dll = Dll(self.clock)
        self.runtime = {}
        for name in evidence.RUNTIME_NAMES:
            path = self.output / (name + '.mock.txt')
            path.write_text('纯文件模拟：' + name, encoding='utf-8')
            self.runtime[name] = path
        self.source = evidence.provenance(ROOT, self.runtime, IDENTITY)
        # 只替换纯文件验证器读身份的对象，不修改环境或任何cloud guard。
        for replacement in (patch.object(live_sinks.C, 'CDLL', return_value=self.dll),
                            patch.object(live_sinks.C, 'WinDLL', side_effect=AssertionError('禁止Win32'), create=True),
                            patch.object(live_sinks, 'NativeWindow', Window),
                            patch.object(live_sinks, 'time', self.clock),
                            patch.object(evidence, 'time', self.clock),
                            patch.object(cloud_interactive, 'os', SimpleNamespace(environ=ENV_IDENTITY)),
                            patch.object(subprocess, 'Popen', side_effect=AssertionError('禁止子进程')),
                            patch.object(socket, 'socket', side_effect=AssertionError('禁止网络'))):
            replacement.start()
            self.addCleanup(replacement.stop)
        self.config = native.configuration()

    def make_sink(self, number=1):
        client = Client(100 + number, self.dll)
        sinks = live_sinks.LiveSinks(self.runtime['oreach_windows_media.dll'], client, self.output,
                                     round_number=number, config=self.config, provenance=self.source)
        return sinks, client

    def make_round(self, number, decoder='moonlight-h264-software'):
        sinks, client = self.make_sink(number)
        sinks.collector.mark('configured', context=copy.deepcopy(self.config['context']), options=copy.deepcopy(self.config['options']))
        sinks.collector.mark('paired', attempt='windows-live-first' if number == 1 else 'windows-live-restore')
        sinks.start_client()
        first_index, first_pts = (1 << 40) + 100, (1 << 50) + 200
        self.dll.emit(5, first_index, first_pts)
        self.dll.emit(6, first_index, first_pts)
        sinks.set_volume(100)
        for frame in range(1, 60):
            self.clock.sleep(1 / 30)
            self.dll.emit(5, first_index + frame, first_pts + frame * 33333)
            self.dll.emit(6, first_index + frame, first_pts + frame * 33333)
        stats = dict(frames_received=60, frames_decoded=60, frames_presented=60, video_packets_dropped=0,
                     decoder_name=decoder, last_presented_pts_us=first_pts + 59 * 33333,
                     last_presented_monotonic_us=self.clock.now // 1000, audio_frames_played=8192,
                     audio_source='sdl_device_callback')
        self.dll.emit(8, payload=stats)
        self.dll.emit(7, value=8192)
        self.clock.sleep(30)
        observed = dict(keys_down=0, buttons_down=0, button_clicks=number, text=f'round{number}-random',
                        editor_focused=True, nonce='test-nonce')
        sinks.collector.mark('input_held', observation=dict(observed, keys_down=1))
        client.final = stats
        sinks.close_client()
        sinks.collector.mark('input_released', observation=observed)
        sinks.close()
        record = dict(round=number, **evidence.round_summary(sinks.collector, sinks.trace.name),
                      input_expected=observed['text'], input_observed=observed,
                      render_readback_ocr='test-nonce ' + observed['text'], screenshot=f'live-{number}.bmp')
        return record, copy.deepcopy(sinks.collector.records), sinks

    def bundle(self, decoder='moonlight-h264-software'):
        rounds = [self.make_round(number, decoder)[0] for number in (1, 2)]
        for name in evidence.ARTIFACT_NAMES:
            if name.endswith('.bmp'):
                (self.output / name).write_bytes(b'file-only-model' * 100)
            elif name.endswith('.json'):
                (self.output / name).write_text('{}', encoding='utf-8')
        return dict(auto_schema=evidence.SCHEMA, provenance=self.source, **IDENTITY,
                    lock_sha256=self.source['lock_sha256'], kind='windows_native_loopback', status='passed',
                    route='loopback', audio_output_driver='wasapi', rounds=rounds, nonce='test-nonce',
                    cleanup_completed=True, second_connection_succeeded=True,
                    process_cleanup=dict(sunshine_exited=True, sunshine_reader_joined=True, input_process_exited=True,
                                         input_window_alive=False, sunshine_pid=300, input_pid=301))

    def seal(self, value):
        value['artifacts'] = {name: evidence.digest(self.output / name) for name in evidence.ARTIFACT_NAMES}
        path = self.output / 'live-evidence.json'
        path.write_text(json.dumps(value), encoding='utf-8')
        return path

    def check(self, value):
        return cloud_interactive.verify_live_evidence(self.seal(value), self.output, self.runtime)

    def test_actual_options_and_initial_volume(self):
        sinks, client = self.make_sink()
        self.assertEqual(self.dll.calls, [('options', (1, 1, 0, 0, None, None, None)), ('volume', (9, 2, 0, None))])
        self.assertEqual(sinks.binding['context'], evidence.context_value(self.dll.context))
        self.assertEqual(self.dll.native_binding.native_object, sinks.binding['hwnd'])
        self.assertIs(client.video, sinks.video)
        self.assertIs(client.audio, sinks.audio)

    def test_two_auto_software_rounds_through_public_verifier(self):
        value = self.bundle()
        self.assertEqual(self.check(value)['status'], 'passed')
        self.assertNotEqual(value['rounds'][0]['binding']['sink_handle'], value['rounds'][1]['binding']['sink_handle'])

    def test_hardware_name_is_observed_without_gpu_acceptance(self):
        value = self.bundle('moonlight-h264-hardware')
        self.check(value)
        value['rounds'][0]['gpu_validation'] = 'passed'
        with self.assertRaisesRegex(ValueError, 'GPU'):
            self.check(value)

    def test_raw_callback_preserves_64bit_and_copies_payload(self):
        record, rows, _ = self.make_round(1)
        self.assertGreater(next(row['frame_index'] for row in rows if row.get('kind') == 5), 1 << 32)
        self.assertGreater(record['final_statistics']['last_presented_pts_us'], 1 << 32)
        evidence.verify_round(rows, record, self.source)

    def test_actual_idr_and_error_callback_path(self):
        sinks, client = self.make_sink()
        self.dll.emit(11)
        sinks.poll()
        self.assertEqual(client.calls, [('request_idr', 101)])
        self.dll.emit(9, payload={'error': '真实错误模型'}, status=-12)
        with self.assertRaises(RuntimeError):
            sinks.poll()

    def test_callback_parse_failure_is_retained(self):
        sinks, _ = self.make_sink()
        raw, payload = native.data(b'{broken')
        event = native.Event(context=self.dll.context, kind=8, payload=payload)
        self.dll.events.on_event(None, C.pointer(event))
        self.assertEqual(sinks.collector.records[-2]['payload'], '{broken')
        self.assertEqual(sinks.collector.records[-1]['type'], 'callback_failed')
        with self.assertRaises(RuntimeError):
            sinks.poll()

    def test_options_failure_saves_actual_attempt_and_releases(self):
        self.dll.options_rc = -8
        with self.assertRaises(RuntimeError):
            self.make_sink()
        rows = [json.loads(line) for line in (self.output / 'live-auto-1.jsonl').read_text().splitlines()]
        self.assertEqual(evidence.only(rows, 'options')['rc'], -8)
        self.assertEqual(evidence.only(rows, 'destroyed')['rc'], 0)
        self.assertFalse(any(row['type'] == 'volume' for row in rows))

    def test_destroy_failure_keeps_handle_and_evidence(self):
        sinks, _ = self.make_sink()
        self.dll.destroy_rc = -4
        with self.assertRaises(RuntimeError):
            sinks.close()
        self.assertEqual(sinks.handle.value, 1)
        self.assertTrue(sinks.trace.is_file())
        self.assertFalse(any(row['type'] == 'window_closed' for row in sinks.collector.records))

    def test_repeated_close_preserves_failure_trace(self):
        _, rows, sinks = self.make_round(1)
        before = sinks.trace.read_bytes()
        sinks.close()
        self.assertEqual(sinks.trace.read_bytes(), before)
        self.assertEqual(sinks.collector.records, rows)

    def test_constructor_failure_does_not_enter_uninitialized_audio_subclass(self):
        class AudioObserved(live_sinks.LiveSinks):
            def close(self):
                raise AssertionError('子类音频观察器尚未初始化')
        self.dll.options_rc = -8
        with patch.object(live_sinks, 'LiveSinks', AudioObserved), self.assertRaisesRegex(RuntimeError, 'ABI failed: -8'):
            live_sinks.LiveSinks(self.runtime['oreach_windows_media.dll'], Client(101, self.dll), self.output,
                                 round_number=1, config=self.config, provenance=self.source)
        self.assertEqual(self.dll.calls[-1], ('destroy', (1, None)))

    def test_late_callback_survives_save_and_is_rejected(self):
        record, _, sinks = self.make_round(1)
        self.dll.emit(6, (1 << 40) + 9999, 12)
        sinks.save_evidence()
        rows = [json.loads(line) for line in sinks.trace.read_text(encoding='utf-8').splitlines()]
        self.assertEqual(rows[-1]['kind'], 6)
        with self.assertRaises(ValueError):
            evidence.verify_round(rows, record, self.source)

    def test_original_frame_and_time_thresholds(self):
        record, rows, _ = self.make_round(1)
        for fault in ('too-short', 'late-first', 'few-frames', 'no-audio'):
            changed = copy.deepcopy(rows)
            start = evidence.only(changed, 'client_start')
            if fault == 'too-short':
                end = evidence.only(changed, 'client_close')
                delta = end['observed_monotonic_ns'] - start['observed_monotonic_ns'] - 5_000_000_000
                for row in changed[end['seq'] - 1:]:
                    row['observed_monotonic_ns'] -= delta
            elif fault == 'late-first':
                for row in changed[start['seq']:]:
                    row['observed_monotonic_ns'] += 11_000_000_000
            elif fault == 'few-frames':
                changed = [row for row in changed if not (row.get('kind') in (5, 6) and row['frame_index'] == (1 << 40) + 159)]
            else:
                changed = [row for row in changed if row.get('kind') != 7]
            for seq, row in enumerate(changed, 1):
                row['seq'] = seq
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                evidence.verify_round(changed, record, self.source)

    def test_wrong_context_duplicate_frames_and_pts_are_rejected(self):
        record, rows, _ = self.make_round(1)
        for fault in ('context', 'duplicate-decoded', 'duplicate-presented', 'pts', 'truncated-index', 'time', 'binding'):
            changed = copy.deepcopy(rows)
            callbacks = [row for row in changed if row['type'] == 'callback']
            decoded = [row for row in callbacks if row['kind'] == 5]
            presented = [row for row in callbacks if row['kind'] == 6]
            if fault == 'context':
                presented[0]['context']['generation'] += 1
            elif fault.startswith('duplicate'):
                target = decoded if fault.endswith('decoded') else presented
                target[1]['frame_index'] = target[0]['frame_index']
            elif fault == 'pts':
                presented[0]['pts_us'] += 1
            elif fault == 'truncated-index':
                presented[0]['frame_index'] &= 0xffffffff
            elif fault == 'time':
                presented[0]['observed_monotonic_ns'] = 1
            else:
                presented[0]['binding_id'] = 'another-round'
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                evidence.verify_round(changed, record, self.source)

    def test_old_options_and_bad_decoder_are_rejected(self):
        record, rows, _ = self.make_round(1)
        for fault in ('software-options', 'native-input', 'initial-volume', 'decoder-summary', 'decoder-payload', '120fps'):
            changed, summary = copy.deepcopy(rows), copy.deepcopy(record)
            if fault in ('software-options', 'native-input'):
                evidence.only(changed, 'options')['arguments']['hardware' if fault == 'software-options' else 'native_input'] = 0 if fault == 'software-options' else 1
            elif fault == 'initial-volume':
                next(row for row in changed if row['type'] == 'volume')['arguments']['percent'] = 100
            elif fault == 'decoder-summary':
                summary['decoder_name'] = 'moonlight-h264-hardware'
            elif fault == 'decoder-payload':
                row = next(row for row in changed if row.get('kind') == 8)
                payload = json.loads(row['payload'])
                payload['decoder_name'] = 'protocol-guessed-decoder'
                row['payload'] = json.dumps(payload)
            else:
                evidence.only(changed, 'configured')['options']['fps'] = 120
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                evidence.verify_round(changed, summary, self.source)

    def test_final_statistics_and_lifecycle_are_required(self):
        record, rows, _ = self.make_round(1)
        for kind in ('client_close', 'client_closed', 'destroyed', 'window_closed', 'quiescent', 'input_held', 'input_released'):
            changed = [row for row in rows if row['type'] != kind]
            with self.subTest(missing=kind), self.assertRaises(ValueError):
                evidence.verify_round(changed, record, self.source)
        final = [row for row in rows if row.get('kind') == 8][-1]
        changed = copy.deepcopy(rows)
        bad = json.loads(final['payload'])
        bad['frames_decoded'] += 1
        changed[final['seq'] - 1]['payload'] = json.dumps(bad)
        with self.assertRaisesRegex(ValueError, '计数不一致'):
            evidence.verify_round(changed, record, self.source)
        changed = [row for row in rows if row['seq'] != final['seq']]
        for seq, row in enumerate(changed, 1):
            row = dict(row, seq=seq)
            changed[seq - 1] = row
        with self.assertRaisesRegex(ValueError, '最后统计'):
            evidence.verify_round(changed, record, self.source)

    def test_hash_missing_trace_and_private_path_are_rejected(self):
        value = self.bundle()
        path = self.seal(value)
        (self.output / 'live-auto-1.jsonl').write_text('{}\n', encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'hash'):
            cloud_interactive.verify_live_evidence(path, self.output, self.runtime)
        for fault in ('missing', 'private'):
            changed = copy.deepcopy(value)
            if fault == 'missing':
                del changed['artifacts']['live-auto-1.jsonl']
            else:
                changed['artifacts']['../private-host/state.json'] = '0' * 64
            with self.subTest(fault=fault), self.assertRaisesRegex(ValueError, '白名单'):
                evidence.verify_auto_evidence(changed, self.output, self.source)

    def test_wrong_source_binary_and_old_evidence_are_rejected(self):
        value = self.bundle()
        self.seal(value)
        for fault in ('old', 'source', 'binary', 'run', 'lock'):
            changed = copy.deepcopy(value)
            if fault == 'old':
                del changed['auto_schema']
            elif fault == 'source':
                changed['provenance']['sources'][evidence.SOURCE_PATHS[0]] = '0' * 64
            elif fault == 'binary':
                changed['provenance']['binaries']['oreach_windows_media.dll'] = '0' * 64
            elif fault == 'run':
                changed['run_attempt'] = '2'
            else:
                changed['lock_sha256'] = '0' * 64
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                self.check(changed)
        self.runtime['oreach_windows_media.dll'].write_bytes(b'changed runtime')
        with self.assertRaisesRegex(ValueError, '来源/hash'):
            self.check(value)

    def test_reusing_round_trace_or_identity_is_rejected(self):
        value = self.bundle()
        value['rounds'][1] = copy.deepcopy(value['rounds'][0])
        value['rounds'][1]['round'] = 2
        with self.assertRaises(ValueError):
            self.check(value)

    def test_existing_input_audio_and_cleanup_gates_remain(self):
        value = self.bundle()
        for fault in ('wasapi', 'nonce', 'button', 'text', 'ocr', 'process', 'window', 'second', 'cleanup'):
            changed = copy.deepcopy(value)
            if fault == 'wasapi':
                changed['audio_output_driver'] = 'dummy'
            elif fault in ('nonce', 'second', 'cleanup'):
                changed[dict(nonce='nonce', second='second_connection_succeeded', cleanup='cleanup_completed')[fault]] = ''
            elif fault in ('button', 'text'):
                changed['rounds'][0]['input_observed']['button_clicks' if fault == 'button' else 'text'] = 0 if fault == 'button' else 'wrong'
            elif fault == 'ocr':
                changed['rounds'][0]['render_readback_ocr'] = 'unrelated'
            else:
                changed['process_cleanup']['sunshine_exited' if fault == 'process' else 'input_window_alive'] = fault == 'window'
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                self.check(changed)

    def test_concurrent_callbacks_have_locked_order(self):
        sinks, _ = self.make_sink()
        workers = [threading.Thread(target=lambda offset=i: [self.dll.emit(5, (1 << 40) + offset * 20 + n, n) for n in range(20)]) for i in range(4)]
        for worker in workers:
            worker.start()
        for worker in workers:
            worker.join()
        rows = sinks.collector.records
        self.assertEqual(len(sinks.collector.decoded), 80)
        self.assertEqual([row['seq'] for row in rows], list(range(1, len(rows) + 1)))
        self.assertEqual([row['observed_monotonic_ns'] for row in rows], sorted(row['observed_monotonic_ns'] for row in rows))

    def test_cloud_preflight_and_explicit_public_copy_are_wired(self):
        tree = ast.parse((ROOT / 'scripts/media/cloud_interactive.py').read_text(encoding='utf-8'))
        main = next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == 'main')
        source = ast.unparse(main)
        self.assertLess(source.index('test_live_auto.py'), source.index('run_live_cloud.main()'))
        self.assertIn('for name in PUBLIC_NAMES:', source)
        self.assertIn("verify_live_evidence(output / 'live-evidence.json', output", source)


def load_tests(loader, tests, pattern):
    # 既有 cloud_interactive 前置入口同时执行可读性模型，无需扩展媒体运行权限。
    tests.addTests(loader.loadTestsFromName('test_live_readability'))
    return tests


if __name__ == '__main__':
    unittest.main(verbosity=2)
