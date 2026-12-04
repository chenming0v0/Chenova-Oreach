# SPDX-License-Identifier: AGPL-3.0-only
"""纯 Python 临时归档与 mock 校验；不启动任何 OCR、媒体或原生程序。"""
import argparse
from copy import deepcopy
import hashlib
import io
import json
import os
from pathlib import Path
import stat
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock
import urllib.error
import zipfile

import ocr_fixture_probe as probe
import ocr_fixture_source as source
import desktop


def metadata():
    repository = {'id': source.REPOSITORY_ID, 'full_name': source.REPOSITORY}
    run = {'id': source.FIXTURE['run_id'], 'run_attempt': 1,
           'head_sha': source.FIXTURE['head_sha'], 'status': 'completed', 'conclusion': 'failure',
           'repository': repository, 'head_repository': dict(repository)}
    artifact = {'id': source.FIXTURE['artifact_id'], 'name': source.FIXTURE['artifact_name'],
                'size_in_bytes': source.FIXTURE['zip_size'], 'expired': False,
                'digest': 'sha256:' + source.FIXTURE['zip_sha256'], 'workflow_run': {
                    'id': source.FIXTURE['run_id'], 'head_sha': source.FIXTURE['head_sha'],
                    'repository_id': source.REPOSITORY_ID, 'head_repository_id': source.REPOSITORY_ID}}
    return run, artifact


def cloud_environment():
    return {'GITHUB_ACTIONS': 'true', 'RUNNER_ENVIRONMENT': 'github-hosted',
            'RUNNER_OS': 'Windows', 'RUNNER_ARCH': 'X64', 'COMPUTERNAME': 'cloud-fixture',
            'GITHUB_REPOSITORY': source.REPOSITORY, 'GITHUB_SHA': 'a' * 40,
            'GITHUB_RUN_ID': '123', 'GITHUB_RUN_ATTEMPT': '1', 'GH_TOKEN': 'secret-test-token'}


class FixtureTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(
            prefix='ocr-fixture-mock-', dir=os.environ.get('OCR_FIXTURE_TEST_TEMP'))
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.output = self.root / 'public'
        self.output.mkdir()
        self.picture = self.root / 'mock.bmp'
        # 仅供命令 mock 的字节哨兵，永远不交给真实 OCR。
        self.image = b'fixed-original-image-sentinel-for-mocks'
        self.picture.write_bytes(self.image)
        self.image_hash = hashlib.sha256(self.image).hexdigest()
        self.good_text = source.EXPECTED['nonce'] + '\n' + source.EXPECTED['input_text']

    def archive(self, change=None):
        identity = {'source_sha': source.FIXTURE['head_sha'], 'run_id': str(source.FIXTURE['run_id']),
                    'run_attempt': '1'}
        evidence = {**identity, 'status': 'failed', 'stage': 'round-1-text', 'error': 'original-failure',
                    'rounds': [], 'last_os_observation': {
                        'nonce': source.EXPECTED['nonce'], 'text': source.EXPECTED['input_text'],
                        'button_clicks': 1, 'buttons_down': 0, 'keys_down': 0, 'editor_focused': True},
                    'artifacts': {'live-1.bmp': self.image_hash}, 'ocr_runs': [{
                        'round': 1, 'command': ['tesseract.exe'], 'returncode': 0,
                        'input_image': 'live-1.bmp', 'input_image_sha256': self.image_hash,
                        'stdout': '', 'stderr': 'original-stderr'}]}
        tooling = {**identity, 'version': 'tesseract v5.5.0.20241111', 'languages': ['eng'],
                   'executable_sha256': source.TOOL_SHA256, 'english_model_sha256': source.MODEL_SHA256}
        if change:
            change(evidence)
        raw = json.dumps(evidence).encode()
        path = self.root / 'fixture.zip'
        with zipfile.ZipFile(path, 'w', compression=zipfile.ZIP_STORED) as archive:
            archive.writestr('media-interactive-evidence/live-evidence.json', raw)
            archive.writestr('media-interactive-evidence/BUILD-INFO.json',
                             json.dumps({**identity, 'repository': source.REPOSITORY}))
            archive.writestr('media-interactive-preparation/tooling-manifest.json', json.dumps(tooling))
            archive.writestr(source.FIXTURE['image_member'], self.image)
            archive.writestr('ignored/private-host/ticket.txt', 'PRIVATE-SENTINEL')
            archive.writestr('crc-check.txt', 'CRC-SENTINEL')
        pins = {'zip_size': path.stat().st_size, 'zip_sha256': probe.digest(path),
                'image_sha256': self.image_hash, 'evidence_sha256': hashlib.sha256(raw).hexdigest()}
        return path, pins

    def test_metadata_exact_identity_and_rejections(self):
        run, artifact = metadata()
        self.assertEqual(source.validate_metadata(run, artifact)['api_run']['run_attempt'], 1)
        cases = [('run', ('head_sha',), 'b' * 40), ('run', ('run_attempt',), 2),
                 ('run', ('id',), 99), ('run', ('conclusion',), 'success'),
                 ('run', ('repository', 'id'), 99), ('run', ('head_repository', 'full_name'), 'fork/repo'),
                 ('artifact', ('id',), 99), ('artifact', ('name',), 'other-attempt'),
                 ('artifact', ('digest',), 'sha256:' + '0' * 64), ('artifact', ('expired',), True),
                 ('artifact', ('size_in_bytes',), 1), ('artifact', ('workflow_run', 'id'), 99),
                 ('artifact', ('workflow_run', 'head_repository_id'), 99)]
        for kind, keys, value in cases:
            with self.subTest(kind=kind, keys=keys):
                documents = {'run': deepcopy(run), 'artifact': deepcopy(artifact)}
                target = documents[kind]
                for key in keys[:-1]:
                    target = target[key]
                target[keys[-1]] = value
                with self.assertRaises(ValueError):
                    source.validate_metadata(documents['run'], documents['artifact'])

    def download_mock(self, location, bad_metadata=False):
        run, artifact = metadata()
        if bad_metadata:
            artifact['id'] = 99
        redirect = urllib.error.HTTPError(source.API_ROOT, 302, 'redirect',
                                          {'Location': location}, io.BytesIO())
        opener = mock.Mock()
        opener.open.side_effect = [io.BytesIO(json.dumps(run).encode()),
                                   io.BytesIO(json.dumps(artifact).encode()), redirect,
                                   io.BytesIO(b'archive-download-sentinel')]
        return opener

    def test_download_stays_on_fixed_source_and_does_not_forward_token(self):
        location = 'https://productionresultssa1.blob.core.windows.net/artifact?sig=PRIVATE-SIGNATURE'
        opener = self.download_mock(location)
        with mock.patch.object(source.urllib.request, 'build_opener', return_value=opener):
            source.download_archive('PRIVATE-TOKEN', self.root / 'download.zip', self.output)
        requests = [call.args[0] for call in opener.open.call_args_list]
        self.assertEqual([request.full_url for request in requests[:3]], [
            source.API_ROOT + '/actions/runs/46735646567/attempts/1',
            source.API_ROOT + '/actions/artifacts/15541757614',
            source.API_ROOT + '/actions/artifacts/15541757614/zip'])
        self.assertTrue(all(request.get_header('Authorization') == 'Bearer PRIVATE-TOKEN'
                            for request in requests[:3]))
        self.assertIsNone(requests[3].get_header('Authorization'))
        public = (self.output / 'source.json').read_text(encoding='utf-8')
        self.assertNotIn('PRIVATE-', public)

    def test_wrong_metadata_prevents_archive_download(self):
        opener = self.download_mock('https://example.invalid/?sig=PRIVATE', bad_metadata=True)
        with mock.patch.object(source.urllib.request, 'build_opener', return_value=opener):
            with self.assertRaises(ValueError):
                source.download_archive('token', self.root / 'download.zip', self.output)
        self.assertEqual(opener.open.call_count, 2)
        self.assertFalse((self.root / 'download.zip').exists())

    def test_unexpected_download_host_is_rejected(self):
        opener = self.download_mock('https://blob.core.windows.net.attacker.invalid/x?sig=PRIVATE')
        with mock.patch.object(source.urllib.request, 'build_opener', return_value=opener):
            with self.assertRaisesRegex(ValueError, '来源不符'):
                source.download_archive('token', self.root / 'download.zip', self.output)
        self.assertEqual(opener.open.call_count, 3)

    def test_signed_download_error_does_not_disclose_url(self):
        location = 'https://productionresultssa1.blob.core.windows.net/x?sig=PRIVATE'
        opener = self.download_mock(location)
        sequence = list(opener.open.side_effect)
        sequence[-1] = urllib.error.HTTPError(location, 403, location, {}, io.BytesIO())
        opener.open.side_effect = sequence
        with mock.patch.object(source.urllib.request, 'build_opener', return_value=opener):
            with self.assertRaisesRegex(RuntimeError, 'HTTP=403') as caught:
                source.download_archive('token', self.root / 'download.zip', self.output)
        self.assertNotIn('PRIVATE', str(caught.exception))

    def test_archive_copies_only_original_image_and_failure_summary(self):
        path, pins = self.archive()
        with mock.patch.dict(source.FIXTURE, pins):
            picture = source.read_fixture(path, self.output)
        self.assertEqual(picture.read_bytes(), self.image)
        files = {p.relative_to(self.output).as_posix() for p in self.output.rglob('*') if p.is_file()}
        self.assertEqual(files, {'fixture/live-1.bmp', 'original-failure.json'})
        summary = json.loads((self.output / 'original-failure.json').read_text(encoding='utf-8'))
        self.assertEqual(summary['original_ocr_runs'][0]['stdout'], '')
        self.assertEqual(summary['expected'], source.EXPECTED)
        self.assertNotIn('PRIVATE-SENTINEL', json.dumps(summary))

    def test_zip_hash_image_hash_and_internal_attempt_rejected(self):
        for field in ('zip_sha256', 'image_sha256', 'run_attempt'):
            with self.subTest(field=field):
                path, pins = self.archive(
                    (lambda evidence: evidence.update(run_attempt='2')) if field == 'run_attempt' else None)
                if field != 'run_attempt':
                    pins[field] = '0' * 64
                with mock.patch.dict(source.FIXTURE, pins), self.assertRaises(ValueError):
                    source.read_fixture(path, self.output)
                self.assertFalse((self.output / 'fixture').exists())

    def test_crc_rejection_even_with_matching_archive_hash(self):
        path, pins = self.archive()
        data = path.read_bytes().replace(b'CRC-SENTINEL', b'CRC-CORRUPT!')
        path.write_bytes(data)
        pins.update(zip_size=len(data), zip_sha256=probe.digest(path))
        with mock.patch.dict(source.FIXTURE, pins), self.assertRaisesRegex(ValueError, 'CRC'):
            source.read_fixture(path, self.output)

    def test_archive_path_escape_links_and_case_collisions_rejected(self):
        for name in ('../escape', '/absolute', 'C:/escape', 'dir\\escape',
                     'dir/../escape', 'dir//escape', 'dir/./escape', 'file:stream'):
            with self.subTest(name=name):
                buffer = io.BytesIO()
                with zipfile.ZipFile(buffer, 'w') as archive:
                    # 绕过 ZipInfo 构造器在 Windows 的分隔符规范化，构造原始恶意成员名。
                    info = zipfile.ZipInfo()
                    info.filename = name
                    archive.writestr(info, b'bad')
                with zipfile.ZipFile(buffer) as archive, self.assertRaises(ValueError):
                    source.validate_members(archive)
        for entries in (['file', 'FILE'], ['symlink']):
            buffer = io.BytesIO()
            with zipfile.ZipFile(buffer, 'w') as archive:
                for name in entries:
                    info = zipfile.ZipInfo(name)
                    if name == 'symlink':
                        info.external_attr = (stat.S_IFLNK | 0o777) << 16
                    archive.writestr(info, b'target')
            with zipfile.ZipFile(buffer) as archive, self.assertRaises(ValueError):
                source.validate_members(archive)

    def comparison(self, outcomes):
        records = []
        with mock.patch.dict(source.FIXTURE, image_sha256=self.image_hash), \
                mock.patch.object(probe.subprocess, 'run', side_effect=outcomes) as process:
            passed = probe.compare(self.root / 'tesseract.exe', self.root / 'tessdata',
                                   self.picture, self.output, [(self.root, '<test-root>')], records)
        self.assertEqual(process.call_count, 2)
        return passed, records, process.call_args_list

    def test_two_fixed_commands_and_successful_sparse_result(self):
        passed, records, calls = self.comparison([
            subprocess.CompletedProcess([], 0, '', 'Estimating resolution as 197\n'),
            subprocess.CompletedProcess([], 0, self.good_text, '')])
        self.assertTrue(passed)
        self.assertEqual([record['status'] for record in records], ['failed', 'passed'])
        self.assertEqual(calls[0].args[0], [str(self.root / 'tesseract.exe'), str(self.picture),
                         'stdout', '--tessdata-dir', str(self.root / 'tessdata'), '-l', 'eng'])
        self.assertEqual(calls[1].args[0], calls[0].args[0] + ['--psm', '11'])
        self.assertEqual(self.picture.read_bytes(), self.image)
        self.assertEqual(json.loads((self.output / 'psm-3.json').read_text())['returncode'], 0)

    def test_empty_wrong_or_nonzero_sparse_result_stays_failed(self):
        for code, text in ((0, ''), (0, source.EXPECTED['nonce']),
                           (0, source.EXPECTED['input_text']), (0, self.good_text[:-1]),
                           (0, self.good_text.replace('round1-', 'round1_')), (1, self.good_text)):
            with self.subTest(code=code, text=text):
                passed, records, _ = self.comparison([
                    subprocess.CompletedProcess([], 0, self.good_text, ''),
                    subprocess.CompletedProcess([], code, text, 'diagnostic-stderr')])
                self.assertFalse(passed)
                self.assertEqual(records[1]['stderr'], 'diagnostic-stderr')
                self.assertEqual(records[1]['returncode'], code)

    def test_only_whitespace_and_case_are_ignored(self):
        text = ' \n'.join(self.good_text.upper())
        self.assertTrue(all(probe.exact_matches(text).values()))
        self.assertFalse(all(probe.exact_matches(self.good_text.replace('0', 'O')).values()))
        self.assertFalse(all(probe.exact_matches(self.good_text.replace('-', '')).values()))

    def test_timeout_and_launch_failure_preserve_both_records(self):
        passed, records, _ = self.comparison([
            subprocess.TimeoutExpired(['unused'], 60, output=b'partial', stderr=b'timeout-stderr'),
            OSError('mock launch failure')])
        self.assertFalse(passed)
        self.assertEqual(records[0]['stdout'], 'partial')
        self.assertEqual(records[0]['stderr'], 'timeout-stderr')
        self.assertEqual(records[0]['error'], 'timeout-60s')
        self.assertEqual(records[1]['returncode'], None)
        self.assertTrue((self.output / 'psm-11.json').is_file())

    def test_cloud_guard_rejects_local_self_hosted_and_wrong_repository_before_io(self):
        valid = cloud_environment()
        with mock.patch.object(desktop, 'os', SimpleNamespace(name='nt', environ=valid)):
            self.assertTrue(probe.hosted_windows())
        for key, value in (('GITHUB_ACTIONS', 'false'), ('RUNNER_ENVIRONMENT', 'self-hosted'),
                           ('COMPUTERNAME', 'HEI1491'), ('RUNNER_OS', 'Linux'),
                           ('RUNNER_ARCH', 'ARM64'), ('GITHUB_REPOSITORY', 'fork/repo')):
            with self.subTest(key=key):
                env = {**valid, key: value}
                args = argparse.Namespace(output=self.root / 'absent', tools_root=self.root / 'tools')
                with mock.patch.object(desktop, 'os', SimpleNamespace(name='nt', environ=env)), \
                        mock.patch.object(source, 'download_archive') as network, \
                        mock.patch.object(probe.subprocess, 'run') as process:
                    with self.assertRaises(RuntimeError):
                        probe.run(args)
                    network.assert_not_called()
                    process.assert_not_called()
                self.assertFalse(args.output.exists())

    def test_overlapping_public_and_tools_directories_are_rejected(self):
        with mock.patch.object(probe, 'hosted_windows', return_value=True), \
                mock.patch.dict(os.environ, cloud_environment()), \
                mock.patch.object(source, 'download_archive') as network:
            for output, tools in ((self.root / 'new', self.root / 'new'),
                                  (self.root / 'new', self.root / 'new/tools'),
                                  (self.root / 'new/public', self.root / 'new')):
                with self.subTest(output=output), self.assertRaises(ValueError):
                    probe.run(argparse.Namespace(output=output, tools_root=tools))
            network.assert_not_called()

    def test_failed_run_persists_diagnostics_manifest_and_excludes_private_tools(self):
        args = argparse.Namespace(output=self.root / 'run-public', tools_root=self.root / 'run-tools')
        archive, pins = self.archive()

        def download(token, target, output):
            self.assertEqual(token, 'secret-test-token')
            self.assertNotIn('GH_TOKEN', os.environ)
            target.write_bytes(archive.read_bytes())

        def prepare(tools, output, result):
            diagnostics = tools / 'diagnostics'
            diagnostics.mkdir()
            (tools / 'private-ticket.txt').write_text('PRIVATE-SENTINEL')
            (diagnostics / 'tesseract-extraction.json').write_text(
                json.dumps({'archive': str(tools / 'setup.exe'), 'returncode': 0}))
            return tools / 'tesseract.exe', tools / 'tessdata'

        with mock.patch.dict(source.FIXTURE, pins), \
                mock.patch.object(probe, 'hosted_windows', return_value=True), \
                mock.patch.dict(os.environ, cloud_environment()), \
                mock.patch.object(source, 'download_archive', side_effect=download), \
                mock.patch.object(probe, 'prepare_tools', side_effect=prepare), \
                mock.patch.object(probe.subprocess, 'run', side_effect=[
                    subprocess.CompletedProcess([], 0, '', 'first-empty'),
                    subprocess.CompletedProcess([], 1, '', 'second-failed')]):
            self.assertFalse(probe.run(args))
        result = json.loads((args.output / 'result.json').read_text(encoding='utf-8'))
        self.assertEqual(result['status'], 'failed')
        self.assertEqual(result['candidate']['source_sha'], 'a' * 40)
        self.assertEqual(len(result['comparisons']), 2)
        self.assertEqual((args.output / 'fixture/live-1.bmp').read_bytes(), self.image)
        manifest = json.loads((args.output / 'manifest.json').read_text())
        for entry in manifest['files']:
            path = args.output / entry['path']
            self.assertEqual(entry['sha256'], probe.digest(path))
            self.assertNotIn(b'PRIVATE-SENTINEL', path.read_bytes())
            self.assertNotIn(b'secret-test-token', path.read_bytes())
        extraction = json.loads((args.output / 'tesseract-extraction.json').read_text())
        self.assertIn('<tools>', extraction['archive'])

    def test_pinned_tool_setup_reuses_existing_helpers_and_records_hashes(self):
        tools = self.root / 'prepare-tools'
        tools.mkdir()
        model = b'mock-pinned-model'
        executable_bytes = b'mock-pinned-executable'
        lock = json.loads((probe.HOSTED / 'ocr-sources.json').read_text(encoding='utf-8'))

        def fetch(url, target, size, sha):
            target.write_bytes(model if target.name == 'eng.traineddata' else b'mock-download')
            return {'url': url, 'actual_size': size, 'actual_sha256': sha}

        def license_file(archive, member, target, sha):
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(b'mock-license')
            return {'archive_member': member, 'sha256': sha}

        def extract(installer, install_dir, diagnostics):
            install_dir.mkdir()
            executable = install_dir / 'tesseract.exe'
            executable.write_bytes(executable_bytes)
            return executable

        result = {}
        with mock.patch.object(probe, 'fetch', side_effect=fetch) as downloader, \
                mock.patch.object(probe, 'extract_pinned_license', side_effect=license_file) as licenses, \
                mock.patch.object(probe, 'extract_ocr', side_effect=extract) as extractor, \
                mock.patch.object(probe, 'probe_ocr', return_value=('tesseract v5.5.0.20241111', ['eng'])) as version, \
                mock.patch.object(source, 'TOOL_SHA256', hashlib.sha256(executable_bytes).hexdigest()), \
                mock.patch.object(source, 'MODEL_SHA256', hashlib.sha256(model).hexdigest()), \
                mock.patch.object(probe.subprocess, 'run') as process:
            executable, tessdata = probe.prepare_tools(tools, self.output, result)
        self.assertEqual(len(downloader.call_args_list), 5)
        self.assertEqual(downloader.call_args_list[0].args, (
            lock['installer']['url'], tools / 'tesseract-ocr-setup.exe',
            lock['installer']['size'], lock['installer']['sha256']))
        self.assertEqual(downloader.call_args_list[3].args, (
            lock['english_model']['url'], tools / 'eng.traineddata',
            lock['english_model']['size'], lock['english_model']['sha256']))
        self.assertEqual(licenses.call_count, 2)
        extractor.assert_called_once()
        version.assert_called_once_with(executable, tessdata, tools / 'diagnostics')
        process.assert_not_called()
        self.assertEqual((tessdata / 'eng.traineddata').read_bytes(), model)
        self.assertEqual(result['tooling']['source_lock_sha256'], source.LOCK_SHA256)
        self.assertEqual({p.name for p in (self.output / 'licenses').iterdir()}, {
            'tesseract-LICENSE', 'leptonica-LICENSE', 'tessdata-fast-LICENSE'})
        self.assertFalse(any(p.suffix in ('.exe', '.dll', '.traineddata')
                             for p in self.output.rglob('*')))

    def test_setup_exception_still_writes_failed_result_and_manifest(self):
        args = argparse.Namespace(output=self.root / 'error-public', tools_root=self.root / 'error-tools')
        with mock.patch.object(probe, 'hosted_windows', return_value=True), \
                mock.patch.dict(os.environ, cloud_environment()), \
                mock.patch.object(source, 'download_archive',
                                  side_effect=RuntimeError('secret-test-token download failed')):
            with self.assertRaises(RuntimeError):
                probe.run(args)
        result = json.loads((args.output / 'result.json').read_text(encoding='utf-8'))
        self.assertEqual(result['status'], 'failed')
        self.assertEqual(result['stage'], 'source')
        self.assertNotIn('secret-test-token', result['error'])
        self.assertTrue((args.output / 'manifest.json').is_file())


if __name__ == '__main__':
    unittest.main()
