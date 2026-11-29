# SPDX-License-Identifier: AGPL-3.0-only
"""仅GitHub执行：裸bash回归、验签失败传递、固定Android来源隔离。"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
from types import SimpleNamespace

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
from msys_tools import bash_path, verification_keyring, verify_signature
from android_host import build_host
from source_lock import load_lock
from android_dependencies import audit_elf


class CloudBuildFixes(unittest.TestCase):
    def test_absolute_msys_interpreter_and_failed_signature(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tools = root / 'MSYS with spaces/usr/bin'; tools.mkdir(parents=True)
            for name in ('bash.exe', 'cygpath.exe', 'pacman.exe', 'pacman-conf.exe', 'pacman-key', 'gpg.exe', 'msys-2.0.dll'):
                (tools / name).write_bytes(b'fixture-not-executable')
            payload = root / 'payload.pkg.tar.zst'; payload.write_bytes(b'fixture')
            signature = root / 'payload.sig'; signature.write_bytes(b'invalid-signature')
            result = subprocess.CompletedProcess([], 1, stdout='gpg: BAD signature\n')
            with mock.patch.dict(os.environ, OREACH_MSYS2_BASH=str(tools / 'bash.exe')):
                with mock.patch('msys_tools.subprocess.run', return_value=result) as run:
                    with self.assertRaises(subprocess.CalledProcessError):
                        verify_signature(signature, payload, root / 'logs', keyring=root / 'keyring')
                    command = run.call_args.args[0]
                    self.assertEqual(command[0], str(tools / 'bash.exe'))
                    self.assertIn('exec /usr/bin/pacman-key --gpgdir "$keyring" --verify "$signature" "$payload"', command[4])
                    self.assertEqual(command[-2:], [str(signature), str(payload)])
                    self.assertIn('BAD signature', (root / 'logs' / (payload.name + '.log')).read_text())
                (tools / 'msys-2.0.dll').unlink()
                with self.assertRaises(RuntimeError):
                    bash_path()

    def test_keyring_snapshot_preserves_official_trust_without_private_keys(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); source = root / 'official'; source.mkdir()
            for name in ('pubring.gpg', 'trustdb.gpg', 'secring.gpg'):
                (source / name).write_bytes(name.encode())
            result = subprocess.CompletedProcess([], 0, stdout='official tool versions\n')
            with mock.patch('msys_tools.bash_path', return_value=root / 'bash.exe'), \
                 mock.patch('msys_tools.subprocess.check_output', return_value='/official\n'), \
                 mock.patch('msys_tools.native_path', return_value=source), \
                 mock.patch('msys_tools.subprocess.run', return_value=result):
                with verification_keyring(root / 'logs') as keyring:
                    for name in ('pubring.gpg', 'trustdb.gpg'):
                        self.assertEqual((keyring / name).read_bytes(), (source / name).read_bytes())
                    self.assertFalse((keyring / 'secring.gpg').exists())
                    self.assertIn('lock-never', (keyring / 'gpg.conf').read_text())
                    self.assertFalse((source / 'gpg.conf').exists())
                self.assertFalse(keyring.exists())

    def test_pacman_success_alone_does_not_accept_untrusted_signature(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); payload = root / 'payload'; payload.write_bytes(b'fixture')
            signature = root / 'payload.sig'; signature.write_bytes(b'fixture-signature')
            for status, code, accepted in [('VALIDSIG fingerprint\n[GNUPG:] TRUST_FULLY 0 pgp', 0, True),
                                            ('VALIDSIG fingerprint\n[GNUPG:] TRUST_UNDEFINED 0 pgp', 0, False),
                                            ('TRUST_FULLY 0 pgp', 0, False),
                                            ('VALIDSIG fingerprint\n[GNUPG:] TRUST_FULLY 0 pgp', 1, False)]:
                results = [subprocess.CompletedProcess([], 0, stdout='pacman-key exit 0\n'),
                           subprocess.CompletedProcess([], code, stdout='[GNUPG:] ' + status + '\n')]
                with self.subTest(status=status, code=code), \
                     mock.patch('msys_tools.bash_path', return_value=root / 'bash.exe'), \
                     mock.patch('msys_tools.subprocess.run', side_effect=results):
                    if accepted:
                        self.assertEqual(len(verify_signature(signature, payload, root / 'logs', keyring=root)), 64)
                    else:
                        with self.assertRaises((ValueError, subprocess.CalledProcessError)):
                            verify_signature(signature, payload, root / 'logs', keyring=root)

    def test_failed_host_build_preserves_generated_compile_metadata(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); work = root / 'host'; work.mkdir()
            for name in ('CMakeCache.txt', 'compile_commands.json', 'build.ninja'):
                (work / name).write_text('generated compilation metadata')
            deps = SimpleNamespace(prefix=root / 'prefix', cmake_args=[], env={})
            failure = subprocess.CalledProcessError(1, ['cmake', '--build'])
            with mock.patch('android_host.execute', side_effect=[None, failure]):
                with self.assertRaises(subprocess.CalledProcessError):
                    build_host(deps, root / 'snapshot', work, root / 'logs')
            for name in ('CMakeCache.txt', 'compile_commands.json', 'build.ninja'):
                self.assertEqual((root / 'logs' / name).read_bytes(), (work / name).read_bytes())
            self.assertFalse((root / 'logs/host-link.map').exists())

    def test_missing_msys_binding_never_falls_back_to_path(self):
        with mock.patch.dict(os.environ, OREACH_MSYS2_BASH=''):
            with self.assertRaises(RuntimeError):
                bash_path()

    def test_host_lock_and_official_complete_boost(self):
        lock = load_lock()
        boost = next(p for p in lock['packages'] if p['id'] == 'boost')
        self.assertEqual(boost['source_kind'], 'release-archive')
        self.assertTrue(boost['archive_url'].startswith('https://github.com/boostorg/boost/releases/download/'))
        self.assertTrue(all(link.get('bundled') for link in boost['gitlinks']))
        self.assertEqual(lock['android_host']['sunshine_base'], 'prepared/sunshine-android-base')
        paths = {p['path'] for p in lock['integration_files']}
        self.assertIn('engine/host/android/stage_upstream.py', paths)
        self.assertIn('third_party/media/patches/sunshine-android/0001-android-platform-lifecycle.patch', paths)

    def test_elf_rejects_4k_alignment_and_unisolated_crypto(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for loads, dynamic in [(' LOAD 0x0 0x0 0x0 0x10 0x10 R E 0x1000', '(NEEDED) [libc.so]'),
                                   (' LOAD 0x0 0x0 0x0 0x10 0x10 R E 0x4000', '(NEEDED) [libcrypto.so]')]:
                with mock.patch('android_dependencies.subprocess.check_output', side_effect=[loads, dynamic]):
                    with self.assertRaises(ValueError):
                        audit_elf(root / 'fixture.so', Path('readelf'), root / 'logs', shared_runtime=True)


if __name__ == '__main__':
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('回归只在GitHub执行')
    unittest.main(verbosity=2)
