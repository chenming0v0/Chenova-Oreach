# SPDX-License-Identifier: AGPL-3.0-only
"""前置检查的失败传播与来源路径；不执行任何设备命令。"""
import ast
from pathlib import Path
import subprocess
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import Mock

SOURCE = Path(__file__).with_name('cloud_pair.py')
TREE = ast.parse(SOURCE.read_text(encoding='utf-8'))


class ReadinessWiringTests(unittest.TestCase):
    def invoke(self, run):
        function = next(n for n in TREE.body if isinstance(n, ast.FunctionDef) and n.name == 'ensure_devices_ready')
        namespace = {'Path': Path, 'sys': sys, 'subprocess': SimpleNamespace(run=run), '__file__': str(SOURCE)}
        exec(compile(ast.Module(body=[function], type_ignores=[]), str(SOURCE), 'exec'), namespace)
        args = SimpleNamespace(host='emulator-5554', client='emulator-5556', case='realSystemPipControl',
                               audio=True, output=Path('memory'))
        namespace['ensure_devices_ready'](args)

    def test_both_devices_bind_their_own_role_and_evidence(self):
        run = Mock()
        self.invoke(run)
        self.assertEqual(run.call_count, 2)
        for call, role, serial in zip(run.call_args_list, ('host', 'client'), ('emulator-5554', 'emulator-5556')):
            argv = call.args[0]
            self.assertEqual(call.kwargs, {'check': True})
            self.assertEqual(Path(argv[2]), SOURCE.resolve().parents[4] / 'scripts/media/android_device_readiness.py')
            self.assertEqual(argv[argv.index('--serial') + 1], serial)
            self.assertEqual(argv[argv.index('--phase') + 1], 'pre-case')
            self.assertEqual(argv[argv.index('--label') + 1], f'realSystemPipControl/audio-true/{role}')
            self.assertEqual(Path(argv[-1]), Path('memory/readiness') / role)

    def test_first_device_failure_stops_the_pair(self):
        run = Mock(side_effect=subprocess.CalledProcessError(1, ['mock-readiness']))
        with self.assertRaises(subprocess.CalledProcessError):
            self.invoke(run)
        self.assertEqual(run.call_count, 1)

    def test_second_device_failure_is_not_swallowed(self):
        run = Mock(side_effect=[None, subprocess.CalledProcessError(1, ['mock-readiness'])])
        with self.assertRaises(subprocess.CalledProcessError):
            self.invoke(run)
        self.assertEqual(run.call_count, 2)

    def test_readiness_failure_enters_existing_collection_path_before_install(self):
        main = next(n for n in TREE.body if isinstance(n, ast.FunctionDef) and n.name == 'main')
        def is_readiness(n):
            return (isinstance(n, ast.Expr) and isinstance(n.value, ast.Call) and
                    isinstance(n.value.func, ast.Name) and n.value.func.id == 'ensure_devices_ready')
        owner = next(n for n in main.body if isinstance(n, ast.Try) and any(is_readiness(item) for item in n.body))
        readiness = [item for item in owner.body if is_readiness(item)]
        self.assertEqual(len(readiness), 1)
        self.assertTrue(owner.handlers)
        self.assertTrue(owner.finalbody)
        installs = [n for n in ast.walk(owner) if isinstance(n, ast.Call) and
                    isinstance(n.func, ast.Name) and n.func.id == 'adb' and
                    any(isinstance(a, ast.Constant) and a.value == 'install' for a in n.args)]
        self.assertTrue(installs)
        self.assertTrue(all(n.lineno > readiness[0].lineno for n in installs))


if __name__ == '__main__':
    unittest.main()
