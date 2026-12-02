# SPDX-License-Identifier: AGPL-3.0-only
"""验证探针和运行库的实际暂存与归档；PE 依赖查询使用夹具。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / 'tests/media/windows-client'))
sys.path.insert(0, str(ROOT / 'scripts/media'))
from archive_io import zip_tree
from windows_clients import stage_validation_binaries
from stage_runtime import stage_runtime
from mode_probe.mock_fixtures import BINARIES

WORK = None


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

    def test_producer_stage_includes_probe_in_the_archive(self):
        build = self.build_files()
        output = self.path / 'bundle'
        stage_validation_binaries(build, output / 'native')
        self.assertEqual({p.name for p in (output / 'native').iterdir()}, set(BINARIES))
        archive = self.path / 'bundle-complete.zip'
        zip_tree(output, archive)
        with zipfile.ZipFile(archive) as zipped:
            self.assertEqual(zipped.read('native/mode_probe_validation.exe'),
                             (build / 'bin/mode_probe_validation.exe').read_bytes())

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

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', required=True, type=Path)
    args, rest = parser.parse_known_args()
    WORK = args.work.resolve(); WORK.mkdir(parents=True, exist_ok=True)
    unittest.main(argv=[sys.argv[0], *rest], verbosity=2)
