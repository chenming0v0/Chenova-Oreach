# SPDX-License-Identifier: AGPL-3.0-only
"""暂存/封装与平台必需名单的纯文件回归；PE依赖查询完全mock。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / 'tests/media/windows-client'))
sys.path.insert(0, str(ROOT / 'scripts/media'))
sys.path.insert(0, str(ROOT / 'scripts/release_media'))
from archive_io import inventory, sha256, zip_tree
from provenance import checksum_directory
from windows_clients import stage_validation_binaries
from stage_runtime import stage_runtime
import windows_platform_tests as platform_gate
from mode_probe.mock_fixtures import BINARIES, dump

WORK = None
ADDED = {'realConfigEnvelopeAllowsOnlyItsContinuousPrefixAndKeepsHostEvidence',
         'realConfigSourceRejectsMalformedAndMultipleEnvelopes',
         'realConfigHighStartUsesRequestedFpsWithoutConfirmingThroughput',
         'realConfigCannotBypassHostLimitOrARefreshedFailure',
         'realConfigTruncationAndUnknownVersionsCannotFillMissingModes'}


class ConfigDeliveryTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix='config-delivery-mock-', dir=WORK)
        self.addCleanup(self.directory.cleanup)
        self.path = Path(self.directory.name)

    def build_files(self):
        build = self.path / 'build/bin'; build.mkdir(parents=True)
        for name in BINARIES:
            (build / name).write_bytes(('mock-not-executable:' + name).encode())
        return build.parent

    def test_producer_stage_includes_probe_and_archive_manifests_cover_it(self):
        build = self.build_files()
        output = self.path / 'bundle'
        stage_validation_binaries(build, output / 'native')
        self.assertEqual({p.name for p in (output / 'native').iterdir()}, set(BINARIES))
        dump(output / 'file-manifest.json', inventory(output))
        checksum_directory(output)
        archive = self.path / 'bundle-complete.zip'
        zip_tree(output, archive)
        with zipfile.ZipFile(archive) as zipped:
            self.assertIsNone(zipped.testzip())
            self.assertEqual(zipped.read('native/mode_probe_validation.exe'),
                             (build / 'bin/mode_probe_validation.exe').read_bytes())
            manifest = json.loads(zipped.read('file-manifest.json'))
            entry = next(row for row in manifest if row['path'] == 'native/mode_probe_validation.exe')
            self.assertEqual(entry['sha256'], sha256(build / 'bin/mode_probe_validation.exe'))
            self.assertIn(b'native/mode_probe_validation.exe', zipped.read('SHA256SUMS'))

    def test_missing_probe_is_a_producer_error_before_packaging(self):
        build = self.build_files()
        (build / 'bin/mode_probe_validation.exe').unlink()
        with self.assertRaises(FileNotFoundError):
            stage_validation_binaries(build, self.path / 'bundle/native')
        self.assertFalse((self.path / 'bundle-complete.zip').exists())

    def test_probe_specific_runtime_dependency_is_staged_recursively(self):
        build = self.build_files()
        runtime = self.path / 'runtime'; stage_validation_binaries(build, runtime)
        deps = self.path / 'deps'; deps.mkdir()
        for name in ('probe-only.dll', 'probe-transitive.dll'):
            (deps / name).write_bytes(('mock-not-executable:' + name).encode())
        checked = []
        def imports(command, **kwargs):
            self.assertTrue(kwargs['check']); name = Path(command[-1]).name; checked.append(name)
            dependency = {'mode_probe_validation.exe': 'probe-only.dll', 'probe-only.dll': 'probe-transitive.dll'}.get(name)
            return subprocess.CompletedProcess(command, 0, stdout='DLL Name: ' + dependency if dependency else '')
        with mock.patch('stage_runtime.shutil.which', return_value='mock-objdump'), \
             mock.patch.dict(os.environ, SystemRoot=str(self.path / 'mock-windows')), \
             mock.patch('stage_runtime.subprocess.run', side_effect=imports):
            stage_runtime(runtime, [deps])
        self.assertIn('mode_probe_validation.exe', checked)
        self.assertIn('probe-transitive.dll', checked)
        self.assertIn('probe-only.dll', json.loads((runtime / 'runtime-inventory.json').read_text()))

    def expected(self):
        return platform_gate.expected_tests(ROOT / 'desktopApp/src/test/kotlin')[0]

    def results(self, expected, missing=None, altered=None):
        directory = self.path / 'results'; directory.mkdir(exist_ok=True)
        suite = ET.Element('testsuite')
        counts = dict(tests=0, failures=0, errors=0, skipped=0)
        for classname, name in sorted(expected):
            if name == missing:
                continue
            counts['tests'] += 1
            case = ET.SubElement(suite, 'testcase', classname=classname, name=name)
            if (classname, name) == platform_gate.CLOUD_CASE:
                ET.SubElement(case, 'skipped', message='mock: cloud not enabled'); counts['skipped'] += 1
            elif altered and name == altered[0]:
                tag = altered[1]; ET.SubElement(case, tag, message='mock negative case')
                counts['skipped' if tag == 'skipped' else 'failures'] += 1
        for field, value in counts.items():
            suite.set(field, str(value))
        ET.ElementTree(suite).write(directory / 'TEST-mock.xml', encoding='utf-8')
        return directory

    def test_all_96_tests_and_26_required_configuration_methods_remain(self):
        expected = self.expected()
        self.assertEqual(len(expected), 96)
        self.assertEqual(len(platform_gate.CURRENT_STREAM_METHODS), 6)
        self.assertEqual(len(platform_gate.INPUT_QUEUE_METHODS), 8)
        self.assertEqual(len(platform_gate.INPUT_MAPPER_METHODS), 2)
        self.assertEqual(len(platform_gate.STREAM_METHODS), 26)
        self.assertTrue(ADDED <= platform_gate.STREAM_METHODS)
        self.assertEqual(len(platform_gate.STREAM_METHODS - ADDED), 21)
        result = platform_gate.inspect_results(self.results(expected), expected, False)
        self.assertEqual(result['errors'], [])
        self.assertEqual(result['totals'], dict(passed=95, failed=0, skipped=1))
        cases = [case for case in result['cases'] if case['classname'] == platform_gate.STREAM_CLASS]
        self.assertEqual(len(cases), 26)
        self.assertTrue(all(case['status'] == 'passed' for case in cases))

    def test_each_new_method_missing_skipped_or_failed_is_rejected(self):
        expected = self.expected()
        added = (ADDED | platform_gate.CURRENT_STREAM_METHODS
                 | platform_gate.INPUT_QUEUE_METHODS | platform_gate.INPUT_MAPPER_METHODS)
        for name in added:
            for state in ('missing', 'skipped', 'failure'):
                with self.subTest(method=name, state=state):
                    results = self.results(expected, missing=name if state == 'missing' else None,
                                           altered=None if state == 'missing' else (name, state))
                    errors = platform_gate.inspect_results(results, expected, False)['errors']
                    self.assertTrue(any(name in error for error in errors))

    def test_removing_new_method_from_source_is_also_rejected(self):
        source = self.path / 'source'
        shutil.copytree(ROOT / 'desktopApp/src/test/kotlin', source)
        path = next(source.rglob('WindowsStreamConfigurationTest.kt'))
        original = path.read_text(encoding='utf-8')
        for method in ADDED:
            path.write_text(original.replace('@Test fun ' + method, 'fun ' + method), encoding='utf-8')
            with self.subTest(method=method), self.assertRaises(ValueError):
                platform_gate.expected_tests(source)

    def test_absent_junit_cannot_count_as_success(self):
        results = self.path / 'missing-results'; results.mkdir()
        self.assertTrue(platform_gate.inspect_results(results, self.expected(), False)['errors'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', required=True, type=Path)
    args, rest = parser.parse_known_args()
    WORK = args.work.resolve(); WORK.mkdir(parents=True, exist_ok=True)
    unittest.main(argv=[sys.argv[0], *rest], verbosity=2)
