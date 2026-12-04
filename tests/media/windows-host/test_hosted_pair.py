# SPDX-License-Identifier: AGPL-3.0-only
"""仅文件/内存模型：进程双端回收、同源包、原始 ACK 与生产输入证据反例。"""
import copy
import json
import os
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import run_stream_change as runner
import windows_s1_process as processes
import windows_s1_bundle as bundle
import windows_s1_topology as topology
from hosted_pair_evidence import verify_input
from test_stream_change_evidence import capture_fixture


def fake_process(pid, codes):
    value = Mock(pid=pid)
    sequence = iter(codes)
    last = codes[-1]
    value.poll.side_effect = lambda: next(sequence, last)
    value.wait.return_value = last
    return value


class ProcessTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.exchange = self.root / 'exchange'; self.exchange.mkdir()
        self.specs = {role: dict(command=['never-run-java', role], cwd=self.root, env={}, log=self.root / (role + '.log'))
                      for role in ('host', 'client')}

    def execute(self, launched, **kwargs):
        tick = iter(range(10000))
        tree = Mock()
        tree.close.return_value = []
        with patch.object(processes, 'ProcessTree', return_value=tree), patch.object(processes.subprocess, 'Popen', side_effect=launched), \
                patch.object(processes.time, 'monotonic', side_effect=lambda: next(tick)), patch.object(processes.time, 'sleep'):
            result = processes.supervise(self.specs, self.exchange, self.root, timeout=kwargs.pop('timeout', 30), grace=2, **kwargs)
        self.assertTrue(tree.close.called)
        self.assertEqual(json.loads((self.root / 'processes.json').read_text(encoding='utf-8')), result)
        for role in result['processes']:
            self.assertTrue((self.root / (role + '.log')).is_file())
        return result, tree

    def test_two_jvms_complete_without_abort(self):
        result, _ = self.execute([fake_process(1, [0]), fake_process(2, [0])])
        self.assertEqual(result['status'], 'processes_completed')
        self.assertFalse((self.exchange / 'abort').exists())
        self.assertEqual(len(result['processes']), 2)

    def test_client_failure_collects_host_and_client_then_closes_tree(self):
        host, client = fake_process(1, [None, None, 0]), fake_process(2, [3])
        result, _ = self.execute([host, client])
        self.assertEqual(result['status'], 'failed')
        self.assertTrue((self.exchange / 'abort').is_file())
        self.assertEqual(result['processes']['client']['exit_code'], 3)
        host.wait.assert_called_once(); client.wait.assert_called_once()

    def test_second_spawn_failure_closes_first_and_keeps_log(self):
        host = fake_process(1, [None, 0])
        result, _ = self.execute([host, OSError('second JVM failed')])
        self.assertEqual(result['status'], 'failed')
        self.assertIn('second JVM failed', result['error'])
        host.wait.assert_called_once()
        self.assertTrue((self.root / 'client.log').exists())

    def test_timeout_requests_both_finally_before_forced_cleanup(self):
        host, client = fake_process(1, [None]), fake_process(2, [None])
        host.wait.return_value = client.wait.return_value = -9
        result, tree = self.execute([host, client], timeout=2)
        self.assertEqual(result['status'], 'failed')
        self.assertIn('TimeoutError', result['error'])
        self.assertTrue((self.exchange / 'abort').exists())
        self.assertGreaterEqual(tree.remember.call_count, 4)

    def test_auxiliary_window_exit_fails_pair(self):
        result, _ = self.execute([fake_process(1, [None, 0]), fake_process(2, [None, 0])], auxiliary=fake_process(3, [1]))
        self.assertEqual(result['status'], 'failed')
        self.assertIn('OS', result['error'])

    def test_force_kill_after_zero_exit_cannot_pass(self):
        with patch.object(processes, 'ProcessTree') as factory, patch.object(processes.subprocess, 'Popen',
                side_effect=[fake_process(1, [0]), fake_process(2, [0])]):
            factory.return_value.close.return_value = [99]
            result = processes.supervise(self.specs, self.exchange, self.root)
        self.assertEqual(result['status'], 'failed')
        self.assertEqual(result['forced'], [99])

    def test_cleanup_exception_still_waits_and_collects_both(self):
        host, client = fake_process(1, [0]), fake_process(2, [0])
        with patch.object(processes, 'ProcessTree') as factory, patch.object(processes.subprocess, 'Popen', side_effect=[host, client]):
            factory.return_value.close.side_effect = OSError('cleanup failed')
            result = processes.supervise(self.specs, self.exchange, self.root)
        host.wait.assert_called_once(); client.wait.assert_called_once()
        self.assertEqual(result['status'], 'failed')
        self.assertTrue(result['cleanup_errors'])


class SourceAndAckTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def runtime(self):
        expected = dict(repository='chenming0v0/Chenova-Oreach', source_sha='a'*40, run_id='443', run_attempt='1', lock_sha256='c'*64)
        for name in ('oreach_engine.dll', 'oreach_media_client.dll', 'oreach_windows_media.dll', 'oreach_tsnet.dll'):
            p = self.root / 'install/resources/native' / name
            p.parent.mkdir(parents=True, exist_ok=True); p.write_text('static fixture, never executed', encoding='utf-8')
        p = self.root / 'install/resources/media/sunshine/sunshine.exe'
        p.parent.mkdir(parents=True); p.write_text('static fixture', encoding='utf-8')
        (self.root / 'classpath/0').mkdir(parents=True)
        (self.root / 'classpath/0/class').write_text('fixture', encoding='utf-8')
        producer = dict(expected, run_id='442', run_attempt='2')
        bundle.dump(self.root / 'producer.json', producer)
        manifest = dict(**expected, kind='windows-s1-jvm-runtime', status='built', main_class=bundle.MAIN,
                        classpath=['classpath/0'], producer=producer, producer_sha256=bundle.sha256(self.root / 'producer.json'))
        self.reseal(manifest)
        return manifest, expected

    def reseal(self, manifest):
        manifest['files'] = bundle.file_map(self.root, ('runtime.json', 'SHA256SUMS'))
        bundle.dump(self.root / 'runtime.json', manifest); bundle.seal(self.root)

    def test_explicit_different_producer_run_same_sha_is_accepted(self):
        _, expected = self.runtime()
        self.assertEqual(bundle.verify_runtime(self.root, expected)['producer']['run_id'], '442')

    def test_old_producer_sha_rejected_even_with_valid_resealed_hashes(self):
        manifest, expected = self.runtime()
        manifest['producer']['source_sha'] = 'b'*40
        bundle.dump(self.root / 'producer.json', manifest['producer'])
        manifest['producer_sha256'] = bundle.sha256(self.root / 'producer.json')
        self.reseal(manifest)
        with self.assertRaisesRegex(ValueError, 'source_sha'):
            bundle.verify_runtime(self.root, expected)

    def test_wrong_runtime_run_or_missing_engine_rejected(self):
        manifest, expected = self.runtime()
        with self.assertRaises(ValueError): bundle.verify_runtime(self.root, dict(expected, run_attempt='2'))
        (self.root / 'install/resources/native/oreach_engine.dll').unlink()
        self.reseal(manifest)
        with self.assertRaises(ValueError): bundle.verify_runtime(self.root, expected)

    def test_changed_binary_and_escaped_classpath_rejected(self):
        manifest, expected = self.runtime()
        p = self.root / 'install/resources/native/oreach_engine.dll'
        p.write_text('changed', encoding='utf-8')
        with self.assertRaises(ValueError): bundle.verify_runtime(self.root, expected)
        manifest['classpath'] = ['../outside']
        self.reseal(manifest)
        with self.assertRaises(ValueError): bundle.verify_runtime(self.root, expected)

    def finish(self, exit_code=0):
        report = dict(role='client', source_sha='a'*40, run_id='437', run_attempt='1')
        bundle.dump(self.root / 'client-result.json', dict(source_sha='a'*40, closed=True, surface_released=True,
                    error=None, cleanup_errors=[], pid=9, session_id='approved'))
        args = SimpleNamespace(output=self.root, capture_result_ack=True, role='client')
        return runner.finish_role(args, report, dict(exit_code=exit_code, pid=9))

    def test_missing_ack_never_passes_despite_normal_jvm_exit(self):
        result = self.finish()
        self.assertEqual(result['status'], 'failed')
        self.assertEqual(result['ack_capture'], 'failed')

    def test_failed_process_preserves_closed_original_ack_and_hashes(self):
        path, _, _ = capture_fixture(self.root / 'ack')
        result = self.finish(7)
        self.assertEqual(result['status'], 'failed')
        self.assertEqual(result['ack_capture'], 'complete')
        for p in (path, path.with_suffix('.closed.json')):
            self.assertEqual(result['artifacts'][p.relative_to(self.root).as_posix()], runner.digest(p))

    def test_unclosed_capture_remains_failure_and_raw_file_is_preserved(self):
        path, _, _ = capture_fixture(self.root / 'ack'); path.with_suffix('.closed.json').unlink()
        with patch.object(runner.time, 'monotonic', side_effect=[0, 99]):
            result = self.finish()
        self.assertEqual(result['ack_capture'], 'failed')
        self.assertIn(path.relative_to(self.root).as_posix(), result['artifacts'])

    def test_fixed_same_machine_collision_is_bound_to_real_source(self):
        result = topology.inspect_topology()
        self.assertEqual(len(result['source_files']), 4)
        self.assertEqual(result['status'], 'requires-runtime-endpoint-verification')
        self.assertEqual(result['client_address'], '127.0.0.2')
        self.assertEqual(result['host_address'], '127.0.0.1')
        # 从当前生产源码回退旧选择，确认同机冲突仍被阻断；不触碰本机 socket。
        for name in result['source_files']:
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((topology.ROOT / name).read_bytes())
        worker = self.root / 'engine/core/src/media_manager/worker.rs'
        source = worker.read_text(encoding='utf-8')
        old = source.replace('client_endpoint(r.offer.base_port)?',
                             'LocalGameStreamEndpoint::from_base(std::net::Ipv4Addr::LOCALHOST.into(), r.offer.base_port,)?')
        self.assertNotEqual(old, source)
        worker.write_text(old, encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'same-machine-loopback-port-collision'):
            topology.require_topology(self.root)

    def test_changed_platform_branch_cannot_pass_topology_preflight(self):
        for name in topology.inspect_topology()['source_files']:
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((topology.ROOT / name).read_bytes())
        worker = self.root / 'engine/core/src/media_manager/worker.rs'
        source = worker.read_text(encoding='utf-8')
        for wrong in ('target_os = "linux"', 'target_os = "android"'):
            worker.write_text(source.replace('target_os = "windows"', wrong), encoding='utf-8')
            with self.subTest(branch=wrong), self.assertRaisesRegex(ValueError, 'unrecognized-loopback'):
                topology.require_topology(self.root)


def input_fixture():
    events, rows, media = [], [], []
    messages = []
    def event(kind, body):
        events.append(dict(sequence=len(events)+1, kind=kind, body=body))
        return len(events)
    def observed(shift, frame):
        return dict(pid=10, hwnd=20, nonce='os-nonce', focused=True, trace_truncated=False, shift_pressed=shift,
                    buttons_down=0, frame=frame, key_down=sum(m['message']==256 for m in messages),
                    key_up=sum(m['message']==257 for m in messages), keyboard_messages=copy.deepcopy(messages))
    for i in range(2):
        code, stale, paused, epoch = 65+i, 90-i, 81+i, i+1
        rid = str(i)*32
        messages.append(dict(message=256, wparam=16, repeat=1)); pressed=observed(True, i*10+1)
        refs = [event('mapper_event', dict(key_code=stale, down=d, epoch=epoch, listener='DesktopInputMapper$keyboard$1')) for d in (True,False)]
        event('controller_request', dict(operation='media.input', payload=dict(events=[dict(kind='release_all')])))
        response=dict(schema_version=1,accepted_count=1)
        event('controller_reply', dict(operation='media.input', response=response))
        messages.append(dict(message=257,wparam=16,repeat=1));released=observed(False,i*10+2)
        paused_refs=[event('mapper_event',dict(key_code=paused,down=d,epoch=None,listener='DesktopInputMapper$keyboard$1')) for d in (True,False)]
        event('controller_request',dict(operation='media.stream.change',payload=dict(request_id=rid)))
        for action, message in (('down',256),('up',257)):
            event('queue_send',dict(epoch=epoch+1,payload=dict(events=[dict(kind='key',virtual_key=code,action=action)]),response=response))
            messages.append(dict(message=message,wparam=code,repeat=1))
        rows.append(dict(request_id=rid,from_epoch=epoch,to_epoch=epoch+1,stale_key=stale,paused_key=paused,fresh_key=code,
                         stale_events=refs,paused_events=paused_refs,pressed=pressed,released=released,resumed=observed(False,i*10+3)))
        media.append(dict(status=dict(request_id=rid),release_all=response))
    messages.append(dict(message=256,wparam=16,repeat=1));pressed=observed(True,30)
    messages.append(dict(message=257,wparam=16,repeat=1));released=observed(False,31)
    event('queue_send',dict(epoch=None,payload=dict(events=[dict(kind='release_all')]),response=dict(accepted_count=1)))
    return dict(result=dict(kind='shared-controller-production-mapper-os',retired=True,rows=rows,final_pressed=pressed,final_released=released),
                events=events,media_rows=media,os_pid=10)


class InputEvidenceTests(unittest.TestCase):
    def test_complete_production_component_observations(self):
        self.assertEqual(verify_input(**input_fixture())['switches'],2)

    def test_stale_queue_send_rejected(self):
        value=input_fixture()
        next(e for e in value['events'] if e['kind']=='queue_send')['body']['payload']['events'][0]['virtual_key']=90
        with self.assertRaises(ValueError):verify_input(**value)

    def test_paused_epoch_and_release_order_required(self):
        for field in ('epoch','order'):
            value=input_fixture();row=value['result']['rows'][0]
            if field=='epoch':value['events'][row['paused_events'][0]-1]['body']['epoch']=1
            else:row['stale_events']=row['paused_events']
            with self.subTest(field=field),self.assertRaises(ValueError):verify_input(**value)

    def test_fresh_queue_success_cannot_replace_os_feedback(self):
        value=input_fixture();row=value['result']['rows'][0];row['resumed']=copy.deepcopy(row['released'])
        with self.assertRaises(ValueError):verify_input(**value)

    def test_final_release_and_window_identity_required(self):
        for field,value in (('shift_pressed',True),('pid',999),('trace_truncated',True)):
            data=input_fixture();data['result']['final_released'][field]=value
            with self.subTest(field=field),self.assertRaises(ValueError):verify_input(**data)


if __name__ == '__main__':
    unittest.main()
