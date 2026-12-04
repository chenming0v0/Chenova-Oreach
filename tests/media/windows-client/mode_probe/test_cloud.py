# SPDX-License-Identifier: AGPL-3.0-only
"""纯文件与全mock子进程回归；不伪造可运行云环境，不执行EXE/DLL。"""
import argparse
from contextlib import redirect_stdout
from io import StringIO
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / 'tests/media/windows-client'))
sys.path.insert(0, str(ROOT / 'scripts/media'))
import check_mode_probe
import cloud_checks
from mode_probe import evidence, run_cloud
from mode_probe.mock_fixtures import bundle, dump, log_text
from test_mode_probe import config_result, sample_result

WORK = None


class ConfigCloudTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix='config-mock-', dir=WORK)
        self.addCleanup(self.directory.cleanup)
        self.path = Path(self.directory.name)
        self.bundle = self.path / 'bundle'
        self.expected = bundle(self.bundle, ROOT)
        self.binary = self.bundle / 'native/mode_probe_validation.exe'
        self.output = self.path / 'evidence'

    def native(self, command, **kwargs):
        self.assertTrue(kwargs['check'])
        self.assertEqual(kwargs['timeout'], 180)
        kwargs['stdout'].write(log_text())
        return subprocess.CompletedProcess(command, 0)

    def validate(self, side_effect=None):
        with mock.patch.object(run_cloud.subprocess, 'run', side_effect=side_effect or self.native):
            return run_cloud.run_validation(self.binary, self.output, self.bundle, self.expected, ROOT, True)

    def test_full_log_is_bound_to_producer_runtime_and_manifest(self):
        result = self.validate()
        provenance = evidence.verify_bundle(self.bundle, self.expected, ROOT)
        self.assertEqual(evidence.verify_summary(self.output, provenance, True), result)
        self.assertEqual(result['status'], 'passed')
        self.assertFalse(result['throughput_measured'])
        self.assertTrue(result['probes'][0]['fps_configure_evidence'])
        self.assertEqual(result['probes'][2]['configured_fps'], [30, 60, 90, 120, 144])

    def test_failed_and_timed_out_children_replace_previous_success_and_keep_log(self):
        for failure in (subprocess.CalledProcessError(7, ['mock']), subprocess.TimeoutExpired(['mock'], 180)):
            self.validate()
            def fail(command, **kwargs):
                self.native(command, **kwargs)
                raise failure
            with self.subTest(failure=type(failure).__name__), self.assertRaises(type(failure)):
                self.validate(fail)
            result = evidence.read(self.output / 'mode-probe.json')
            self.assertEqual(result['status'], 'failed')
            self.assertEqual(result['error_type'], type(failure).__name__)
            self.assertNotIn('probes', result)
            self.assertEqual((self.output / 'mode-probe.log').read_text(encoding='utf-8'), log_text())
            if isinstance(failure, subprocess.TimeoutExpired):
                self.assertIn('180秒', result['error'])
            with self.assertRaises(ValueError):
                evidence.verify_summary(self.output, evidence.verify_bundle(self.bundle, self.expected, ROOT), True)

    def test_old_source_missing_log_pull_cleanup_and_lifecycle_fail(self):
        good = log_text()
        changed = json.loads(good.splitlines()[0].split(check_mode_probe.MARKER, 1)[1])
        variants = ['', good.replace(check_mode_probe.IMPLEMENTATION, check_mode_probe.SAMPLE_IMPLEMENTATION),
                    '\n'.join(good.splitlines()[:-1]) + '\n']
        for field in ('initialize_accepted', 'pull_ready', 'cleanup_completed'):
            value = json.loads(json.dumps(changed)); value['modes'][0][field] = False
            variants.append(good.replace(good.splitlines()[0], check_mode_probe.MARKER + json.dumps(value)))
        for text in variants:
            def emit(command, **kwargs):
                kwargs['stdout'].write(text)
                return subprocess.CompletedProcess(command, 0)
            with self.subTest(text=text[:50]), self.assertRaises((AssertionError, ValueError)):
                self.validate(emit)
            self.assertEqual(evidence.read(self.output / 'mode-probe.json')['status'], 'failed')

    def test_missing_binary_and_modified_dll_never_start_child(self):
        for name in evidence.REQUIRED_BINARIES:
            path = self.bundle / 'native' / name
            data = path.read_bytes(); path.unlink()
            with mock.patch.object(run_cloud.subprocess, 'run') as child, self.assertRaises(ValueError):
                run_cloud.run_validation(self.binary, self.output, self.bundle, self.expected, ROOT)
            child.assert_not_called()
            path.write_bytes(data)
        dll = self.bundle / 'native/oreach_windows_media.dll'
        dll.write_bytes(b'mock-modified-dll')
        with mock.patch.object(run_cloud.subprocess, 'run') as child, self.assertRaises(ValueError):
            run_cloud.run_validation(self.binary, self.output, self.bundle, self.expected, ROOT)
        child.assert_not_called()

    def test_wrong_source_run_attempt_manifest_or_incomplete_producer_rejected(self):
        path = self.bundle / 'BUILD-INFO.json'; good = evidence.read(path)
        for field, bad in [('source_sha', 'b' * 40), ('run_id', '388'), ('run_attempt', '2'),
                           ('lock_sha256', '0' * 64), ('checked_out_sha', 'b' * 40),
                           ('windows_media_sources_sha256', '0' * 64), ('status', 'failed')]:
            dump(path, dict(good, **{field: bad}))
            with self.subTest(field=field), self.assertRaises(ValueError):
                evidence.verify_bundle(self.bundle, self.expected, ROOT)
        dump(path, good)
        with self.assertRaises(ValueError):
            evidence.verify_bundle(self.bundle, dict(self.expected, run_id='local-static'), ROOT)

    def test_summary_tampering_cannot_replace_raw_log_validation(self):
        good = self.validate()
        provenance = evidence.verify_bundle(self.bundle, self.expected, ROOT)
        for field, value in [('source_sha', 'b' * 40), ('run_attempt', '2'), ('binary_sha256', '0' * 64),
                             ('library_sha256', '0' * 64), ('log_sha256', '0' * 64), ('probes', []),
                             ('throughput_measured', True)]:
            dump(self.output / 'mode-probe.json', dict(good, **{field: value}))
            with self.subTest(field=field), self.assertRaises(ValueError):
                evidence.verify_summary(self.output, provenance, True)
        dump(self.output / 'mode-probe.json', good)
        (self.output / 'mode-probe.log').write_text('mock-tampered-log', encoding='utf-8')
        with self.assertRaises(ValueError):
            evidence.verify_summary(self.output, provenance, True)

    def test_cli_rejects_forbidden_local_machine_before_any_child(self):
        arguments = ['run_cloud.py', '--binary', str(self.binary), '--bundle', str(self.bundle), '--output', str(self.output)]
        with mock.patch.dict(os.environ, COMPUTERNAME='hei1491'), mock.patch.object(sys, 'argv', arguments), \
             mock.patch.object(subprocess, 'run') as child, self.assertRaises(SystemExit):
            run_cloud.main()
        child.assert_not_called()
        self.assertFalse(self.output.exists())

    def pipeline(self, dll_record=None, failure=None, wrong_checkout=False):
        commands = []
        def native(command, **kwargs):
            commands.append(command)
            name = Path(command[0]).name
            if failure == name:
                kwargs['stdout'].write('mock-partial-native-log\n')
                raise subprocess.TimeoutExpired(command, 180)
            if name == 'abi_loader.exe':
                self.assertEqual(kwargs['timeout'], 180)
                kwargs['stdout'].write(check_mode_probe.MARKER + json.dumps(dll_record or config_result()) + '\n')
                return subprocess.CompletedProcess(command, 0)
            return self.native(command, **kwargs)
        def execute(args, log, **kwargs):
            args = [str(arg) for arg in args]; commands.append(args)
            if len(args) > 2 and args[2].replace('\\', '/').endswith('/mode_probe/run_cloud.py'):
                run_cloud.run_validation(Path(args[args.index('--binary') + 1]), Path(args[args.index('--output') + 1]),
                                         Path(args[args.index('--bundle') + 1]), self.expected, ROOT,
                                         '--require-software' in args)
            elif any(arg.endswith('check_mode_probe.py') for arg in args):
                self.assertIn('--require-config', args); self.assertIn('--require-software', args)
                with mock.patch.object(sys, 'argv', args[2:]), log.open('w', encoding='utf-8') as stream, redirect_stdout(stream):
                    check_mode_probe.main()
            else:
                log.write_text('mock external stage\n', encoding='utf-8')
        with mock.patch.object(cloud_checks, 'build_info', return_value=dict(self.expected)), \
             mock.patch.object(cloud_checks, 'execute', side_effect=execute), \
             mock.patch.object(subprocess, 'check_output', return_value=('b' if wrong_checkout else 'a') * 40), \
             mock.patch.object(subprocess, 'run', side_effect=native):
            cloud_checks.run_checks(self.bundle, self.output)
        return commands

    def test_hosted_pipeline_runs_both_proofs_and_keeps_original_renderer_gate(self):
        commands = self.pipeline()
        info = evidence.read(self.output / 'BUILD-INFO.json')
        self.assertEqual(info['status'], 'passed')
        self.assertEqual(set(info['checks']), {'protocol-c-abi', 'protocol-python-abi', 'windows-c-abi',
                         'decoder-auto-probe', 'decoder-mode-probe', 'decoder-mode-probe-evidence',
                         'fixture', 'renderer', 'renderer-evidence'})
        self.assertTrue(all(status == 'passed' for status in info['checks'].values()))
        self.assertTrue(any(Path(args[0]).name == 'renderer_smoke.exe' and args[-2:] == ['software', 'muted'] for args in commands))
        self.assertIn('mode-probe/mode-probe.json', (self.output / 'SHA256SUMS').read_text(encoding='utf-8'))
        self.assertIn('mode-probe/mode-probe.log', (self.output / 'SHA256SUMS').read_text(encoding='utf-8'))

    def test_dll_old_source_fails_even_if_independent_executable_passes(self):
        with self.assertRaises((AssertionError, RuntimeError)):
            self.pipeline(dll_record=sample_result())
        info = evidence.read(self.output / 'BUILD-INFO.json')
        self.assertEqual(info['status'], 'failed')
        self.assertEqual(info['checks']['decoder-auto-probe'], 'failed')
        self.assertEqual(info['checks']['decoder-mode-probe-evidence'], 'passed')

    def test_independent_timeout_keeps_dll_pass_and_both_failure_artifacts(self):
        with self.assertRaises(RuntimeError):
            self.pipeline(failure='mode_probe_validation.exe')
        info = evidence.read(self.output / 'BUILD-INFO.json')
        self.assertEqual(info['status'], 'failed')
        self.assertEqual(info['checks']['decoder-auto-probe'], 'passed')
        result = evidence.read(self.output / 'mode-probe/mode-probe.json')
        self.assertEqual(result['error_type'], 'TimeoutExpired')
        self.assertIn('mock-partial', (self.output / 'mode-probe/mode-probe.log').read_text())

    def test_dll_timeout_still_collects_independent_diagnostics_and_fails(self):
        with self.assertRaises(RuntimeError):
            self.pipeline(failure='abi_loader.exe')
        info = evidence.read(self.output / 'BUILD-INFO.json')
        self.assertEqual(info['status'], 'failed')
        self.assertEqual(info['checks']['windows-c-abi'], 'failed')
        self.assertEqual(info['checks']['decoder-mode-probe-evidence'], 'passed')

    def test_wrong_actual_checkout_fails_before_native_execution(self):
        with self.assertRaisesRegex(ValueError, 'checkout'):
            self.pipeline(wrong_checkout=True)
        self.assertFalse((self.output / '中文 空格运行目录').exists())
        self.assertEqual(evidence.read(self.output / 'BUILD-INFO.json')['status'], 'failed')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', required=True, type=Path)
    args, rest = parser.parse_known_args()
    WORK = args.work.resolve(); WORK.mkdir(parents=True, exist_ok=True)
    unittest.main(argv=[sys.argv[0], *rest], verbosity=2)
