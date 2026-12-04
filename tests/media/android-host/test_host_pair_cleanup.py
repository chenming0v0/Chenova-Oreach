# SPDX-License-Identifier: AGPL-3.0-only
"""有界清理、退出码与封存顺序的文件/mock 回归，禁止真实进程和信号。"""
import argparse
from contextlib import ExitStack
import copy
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / 'scripts/media'))
import android_host_pair_cleanup as cleanup
import android_device_readiness_io as boundary
from android_device_readiness_io import Blocked, dump
from provenance import checksum_directory

WORK = None


def process(pid, session=100, parent=1, *, writer=False, state='S', start=None):
    return {'pid': pid, 'ppid': parent, 'session': session, 'start_ticks': start or pid * 10,
            'state': state, 'log_writer': writer}


class FakeRuntime:
    def __init__(self, root, *, stubborn=False, immortal=False):
        self.root, self.now = root, 0.0
        self.stubborn, self.immortal = stubborn, immortal
        self.processes = {100: process(100, writer=True), 101: process(101, parent=100),
                          102: process(102, session=102, writer=True),
                          900: process(900, session=900)}
        self.sent, self.pending = [], {}
        self.occupied = False
        self.late_child = False

    def clock(self):
        return self.now

    def snapshot(self, root):
        assert root == self.root
        return copy.deepcopy(self.processes)

    def send(self, item, signum):
        assert item['pid'] != 900, '不能终止其他任务'
        self.sent.append((item['pid'], int(signum)))
        if not self.immortal and (not self.stubborn or int(signum) == 9):
            self.pending[item['pid']] = self.now + 0.15

    def sleep(self, seconds):
        self.now += seconds
        if self.late_child:
            self.late_child = False
            self.processes[103] = process(103, parent=1)
        for pid, when in list(self.pending.items()):
            if self.now >= when:
                with (self.root / 'emulator-host.log').open('ab') as stream:
                    stream.write(f'exit-tail-{pid}\n'.encode())
                if pid == 100:
                    self.processes[pid]['state'] = 'Z'
                else:
                    del self.processes[pid]
                del self.pending[pid]

    def ports(self, wanted):
        return {str(port): [{'protocol': 'tcp', 'state': '0A'}] if self.occupied else [] for port in wanted}


class CleanupTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix=self._testMethodName + '-', dir=WORK))
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        for name in ('run', 'Popen', 'call', 'check_call', 'check_output'):
            self.stack.enter_context(patch.object(subprocess, name, side_effect=AssertionError('禁止真实进程')))
        for name in ('kill', 'execv'):
            self.stack.enter_context(patch.object(cleanup.os, name, side_effect=AssertionError('禁止真实信号或应用')))
        (self.root / 'emulator-host.pid').write_text('100\n')
        (self.root / 'emulator-host.log').write_bytes(b'boot-output\n')
        dump(self.root / 'emulator-host-owner.json', process(100))
        dump(self.root / 'collection-state.json', {'schema_version': 1, 'status': 'passed', 'scenario_count': 13})
        self.runtime = FakeRuntime(self.root)

    def waits(self, code=143, status='waited'):
        (self.root / 'emulator-waits.tsv').write_text(f'host\t100\t{status}\t{code}\n')

    def finish(self, business=0, suite=True):
        result = cleanup.stop(self.root, self.runtime)
        self.waits()
        code = cleanup.finalize(self.root, business, int(result['status'] != 'passed'), suite)
        return result, code

    def test_exit_append_precedes_seal_and_hash_stays_stable(self):
        before = cleanup.log_hashes(self.root)
        result, code = self.finish()
        self.assertEqual((result['status'], code), ('passed', 0))
        self.assertNotEqual(before, cleanup.log_hashes(self.root))
        self.assertEqual({p for p, _ in self.runtime.sent}, {100, 101, 102})
        self.assertEqual(result['stopped_pids'], [100])
        self.assertEqual(cleanup.verify(self.root, self.runtime)['status'], 'passed')
        checksum_directory(self.root)
        sealed = (self.root / 'SHA256SUMS').read_bytes()
        hashes = cleanup.log_hashes(self.root)
        self.runtime.sleep(30)
        self.assertEqual(cleanup.log_hashes(self.root), hashes)
        checksum_directory(self.root)
        self.assertEqual((self.root / 'SHA256SUMS').read_bytes(), sealed)
        saved = json.loads((self.root / 'emulator-cleanup.json').read_text())
        self.assertEqual(saved['waits'][0]['exit_code'], 143)
        self.assertEqual(saved['log_sha256'], hashes)

    def test_targeted_kill_follows_term_deadline_and_waits_for_tail(self):
        self.runtime.stubborn = True
        result, code = self.finish()
        self.assertEqual((result['status'], code), ('passed', 0))
        self.assertGreaterEqual(self.runtime.now, 10)
        self.assertLessEqual(self.runtime.now, 15)
        self.assertEqual({s['signal'] for s in result['signals']}, {'SIGTERM', 'SIGKILL'})
        self.assertIn(b'exit-tail-102', (self.root / 'emulator-host.log').read_bytes())

    def test_late_session_child_is_also_stopped(self):
        self.runtime.late_child = True
        result, code = self.finish()
        self.assertEqual((result['status'], code), ('passed', 0))
        self.assertIn(103, {p for p, _ in self.runtime.sent})

    def test_detached_child_without_log_is_tracked_after_reparent(self):
        self.runtime.processes[104] = process(104, session=104, parent=100)
        original = self.runtime.sleep
        def reparent(seconds):
            original(seconds)
            if 104 in self.runtime.processes:
                self.runtime.processes[104]['ppid'] = 1
        self.runtime.sleep = reparent
        result, code = self.finish()
        self.assertEqual((result['status'], code), ('passed', 0))
        self.assertIn(104, {p for p, _ in self.runtime.sent})

    def test_cleanup_failure_preserves_original_business_error(self):
        self.runtime.immortal = True
        result, code = self.finish(business=37, suite=False)
        self.assertEqual(result['status'], 'failed')
        self.assertEqual(code, 37)
        self.assertLessEqual(self.runtime.now, 15.00001)
        saved = json.loads((self.root / 'emulator-cleanup.json').read_text())
        self.assertEqual(saved['business_exit_code'], 37)
        self.assertEqual(saved['status'], 'failed')
        self.assertEqual(cleanup.verify(self.root, self.runtime)['status'], 'failed')

    def test_cleanup_failure_turns_success_into_failure(self):
        self.runtime.immortal = True
        _, code = self.finish()
        self.assertEqual(code, 1)
        self.assertEqual(json.loads((self.root / 'collection-state.json').read_text())['status'], 'failed')

    def test_original_business_failure_can_be_sealed_after_successful_cleanup(self):
        result, code = self.finish(business=7, suite=False)
        self.assertEqual((result['status'], code), ('passed', 7))
        self.assertEqual(cleanup.verify(self.root, self.runtime)['status'], 'passed')
        self.assertEqual(json.loads((self.root / 'collection-state.json').read_text())['exit_code'], 7)

    def test_port_still_listening_blocks_seal_without_killing_other_task(self):
        self.runtime.occupied = True
        result, code = self.finish()
        self.assertEqual((result['status'], code), ('failed', 1))
        self.assertTrue(result['ports']['5554'])
        self.assertNotIn(900, {p for p, _ in self.runtime.sent})

    def test_child_not_waited_or_not_a_child_blocks_finalize(self):
        for status, code in [('not-stopped', -1), ('waited', 127)]:
            with self.subTest(status=status, code=code):
                cleanup.stop(self.root, self.runtime)
                self.waits(code=code, status=status)
                self.assertEqual(cleanup.finalize(self.root, 0, 0, True), 1)

    def test_post_cleanup_log_append_blocks_seal(self):
        self.finish()
        with (self.root / 'emulator-host.log').open('ab') as stream:
            stream.write(b'unexpected-late-write\n')
        self.assertEqual(cleanup.verify(self.root, self.runtime)['status'], 'failed')

    def test_reused_pid_does_not_authorize_unrelated_session_kill(self):
        snapshot = {100: process(100, start=99999), 105: process(105)}
        selected = cleanup.owned_processes(snapshot, [process(100)], {})
        self.assertEqual(selected, {})

    def test_never_started_avds_allow_failure_evidence_seal(self):
        root = self.root / 'never-started'
        root.mkdir()
        runtime = FakeRuntime(root)
        runtime.processes = {900: process(900, session=900)}
        result = cleanup.verify(root, runtime)
        self.assertEqual(result['status'], 'passed')
        self.assertEqual(result['started_roles'], [])

    def test_live_log_writer_blocks_even_without_owner_record(self):
        root = self.root / 'start-incomplete'
        root.mkdir()
        runtime = FakeRuntime(root)
        self.assertEqual(cleanup.verify(root, runtime)['status'], 'failed')

    def test_real_cli_is_blocked_on_this_machine_before_operations(self):
        with patch.dict(cleanup.os.environ, {}, clear=True), patch.object(boundary.platform, 'node', return_value='hei1491'):
            for action in ('launch', 'stop', 'finalize', 'verify'):
                with self.subTest(action=action), self.assertRaises(Blocked):
                    cleanup.main([action, '--root', str(self.root)])

    def make_proc(self, pid, *, flags='0100001', start=12345):
        directory = self.root / 'proc' / str(pid)
        (directory / 'fd').mkdir(parents=True)
        (directory / 'fdinfo').mkdir()
        fields = ['S', '42', str(pid), str(pid)] + ['0'] * 15 + [str(start)]
        (directory / 'stat').write_text(f'{pid} (qemu (test)) ' + ' '.join(fields) + '\n')
        (directory / 'fd/1').hardlink_to(self.root / 'emulator-host.log')
        (directory / 'fdinfo/1').write_text('flags:\t' + flags + '\n')
        return directory

    def test_proc_identity_writer_flags_and_ports_from_files(self):
        first = self.make_proc(100)
        self.make_proc(900, flags='0100000')
        runtime = cleanup.LinuxRuntime(self.root / 'proc')
        uid = first.stat().st_uid
        with patch.object(cleanup.os, 'getuid', return_value=uid, create=True), \
                patch.object(cleanup.os, 'O_ACCMODE', 3, create=True):
            records = runtime.snapshot(self.root)
        self.assertEqual(records[100]['start_ticks'], 12345)
        self.assertEqual((records[100]['ppid'], records[100]['session']), (42, 100))
        self.assertTrue(records[100]['log_writer'])
        self.assertFalse(records[900]['log_writer'])
        net = self.root / 'proc/net'
        net.mkdir()
        for protocol in ('tcp', 'tcp6', 'udp', 'udp6'):
            (net / protocol).write_text('sl local_address rem_address st\n')
        (net / 'tcp').write_text('sl local_address rem_address st\n'
            '0: 0100007F:15B2 00000000:0000 0A\n'
            '1: 0100007F:15B3 0100007F:1234 06\n')
        ports = runtime.ports([5554, 5555])
        self.assertTrue(ports['5554'])
        self.assertFalse(ports['5555'])
        with patch.object(cleanup.os, 'kill') as send:
            runtime.send(records[100], 15)
            send.assert_called_once_with(100, 15)
            records[100]['start_ticks'] = 99999
            runtime.send(records[100], 9)
            self.assertEqual(send.call_count, 1)

    def test_proc_snapshot_skips_fd_enumeration_without_logs(self):
        root = self.root / 'empty-logs'
        root.mkdir()
        proc_root = self.root / 'empty-logs-proc'
        proc = proc_root / '123'
        (proc / 'fd').mkdir(parents=True)
        (proc / 'fdinfo').mkdir()
        fields = ['S', '42', '123', '123'] + ['0'] * 15 + ['12345']
        (proc / 'stat').write_text('123 (qemu (test)) ' + ' '.join(fields) + '\n')
        runtime = cleanup.LinuxRuntime(proc_root)
        original_iterdir = Path.iterdir

        def deny_fd_scan(path):
            if path.name == 'fd':
                raise PermissionError('simulated inaccessible /proc fd')
            return original_iterdir(path)

        with patch.object(cleanup.os, 'getuid', return_value=proc.stat().st_uid, create=True), \
                patch.object(Path, 'iterdir', deny_fd_scan):
            records = runtime.snapshot(root)
        self.assertFalse(records[123]['log_writer'])

    def test_proc_snapshot_tolerates_unreadable_descriptor_of_other_process(self):
        # run 46825289448：有日志时无关进程 /proc/1114/fd/0 拒绝访问，清理不能因此中断。
        root = self.root / 'denied-fd'
        root.mkdir()
        (root / 'emulator-host.log').write_text('log\n')
        proc_root = self.root / 'denied-fd-proc'
        for pid in (123, 124):
            proc = proc_root / str(pid)
            (proc / 'fd').mkdir(parents=True)
            (proc / 'fdinfo').mkdir()
            (proc / 'fd' / '0').write_text('')
            fields = ['S', '42', str(pid), str(pid)] + ['0'] * 15 + ['12345']
            (proc / 'stat').write_text(f'{pid} (svc) ' + ' '.join(fields) + '\n')
        runtime = cleanup.LinuxRuntime(proc_root)
        original_stat, original_iterdir = Path.stat, Path.iterdir

        def deny_descriptor(path, **kwargs):
            if path.parent.name == 'fd' and path.parent.parent.name == '123':
                raise PermissionError('simulated inaccessible /proc fd entry')
            return original_stat(path, **kwargs)

        def deny_directory(path):
            if path.name == 'fd' and path.parent.name == '124':
                raise PermissionError('simulated inaccessible /proc fd directory')
            return original_iterdir(path)

        with patch.object(cleanup.os, 'getuid', return_value=original_stat(proc_root / '123').st_uid, create=True), \
                patch.object(Path, 'stat', deny_descriptor), patch.object(Path, 'iterdir', deny_directory):
            records = runtime.snapshot(root)
        self.assertEqual(sorted(records), [123, 124])
        self.assertFalse(records[123]['log_writer'])
        self.assertFalse(records[124]['log_writer'])

    def test_launch_isolates_same_pid_records_owner_then_executes_exact_argv(self):
        command = ['/sdk/emulator/emulator', '-avd', 'oreach-host-api34', '-port', '5554']
        def replace_program(binary, argv):
            saved = json.loads((self.root / 'emulator-host-owner.json').read_text())
            self.assertEqual((saved['pid'], saved['session']), (100, 100))
            self.assertEqual((binary, argv), (command[0], command))
            self.assertEqual(isolate.call_count, 1)
        with patch.object(cleanup, 'require_hosted'), \
                patch.object(cleanup.os, 'setsid', create=True) as isolate, \
                patch.object(cleanup.os, 'getpid', return_value=100), \
                patch.object(cleanup, 'process_record', return_value=process(100)), \
                patch.object(cleanup.os, 'execv', side_effect=replace_program) as execute:
            cleanup.main(['launch', '--root', str(self.root), '--role', 'host', '--', *command])
            execute.assert_called_once_with(command[0], command)

    def test_workflow_waits_before_seal_and_preserves_shell_error(self):
        path = Path(__file__).resolve().parents[3] / '.github/workflows/media-control2.yml'
        text = path.read_text(encoding='utf-8').split('  android-host-pair:\n', 1)[1].split('\n  interactive-resource:', 1)[0]
        self.assertLess(text.index('cleanup.py stop'), text.index('wait "$pid"'))
        self.assertLess(text.index('wait "$pid"'), text.index('cleanup.py finalize'))
        self.assertLess(text.index('cleanup.py verify'), text.index('scripts/media/seal_artifact.py'))
        self.assertIn('if (( rc != 0 )); then exit "$rc"; fi', text)
        self.assertIn("steps.emulator-cleanup.outcome == 'success' && steps.onexus-cleanup.outcome == 'success'", text)
        self.assertIn("steps.evidence-seal.outcome == 'success'", text)
        self.assertNotIn('pkill', text)
        self.assertNotIn('emu kill', text)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', required=True, type=Path)
    args, rest = parser.parse_known_args()
    WORK = args.work
    WORK.mkdir(parents=True, exist_ok=False)
    unittest.main(argv=[sys.argv[0], *rest])
