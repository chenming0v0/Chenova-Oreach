# SPDX-License-Identifier: AGPL-3.0-only
"""固定来源下载的纯文件与内存 HTTP 回归；所有请求和退避均 mock。"""
import contextlib
import hashlib
import http.client
import io
from pathlib import Path
import socket
import ssl
import sys
import tarfile
import tempfile
import unittest
from unittest import mock
import urllib.error
import urllib.request

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
import fetch_sources


class SourceDownloadTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.destination = self.root / 'cache/source.tar.gz'
        self.payload = b'immutable source fixture\n'
        self.expected = hashlib.sha256(self.payload).hexdigest()
        self.secret = 'must-not-print-token'
        self.url = f'https://example.test/source.tar.gz?token={self.secret}'
        self.builder = self.enterContext(mock.patch('fetch_sources.urllib.request.build_opener'))
        self.opener = self.builder.return_value.open
        self.sleep = self.enterContext(mock.patch('fetch_sources.time.sleep'))
        self.enterContext(mock.patch('socket.create_connection', side_effect=AssertionError('禁止真实网络')))
        self.log = self.enterContext(contextlib.redirect_stderr(io.StringIO()))

    def response(self, payload=None, headers=b''):
        body = self.payload if payload is None else payload
        wire = b'HTTP/1.1 200 OK\r\n' + headers + b'\r\n' + body
        response = http.client.HTTPResponse(mock.Mock(makefile=lambda *args: io.BytesIO(wire)))
        response.begin()
        self.addCleanup(response.close)
        return response

    def error(self, status):
        return urllib.error.HTTPError(self.url, status, self.secret,
                                      {'Authorization': self.secret}, io.BytesIO(self.secret.encode()))

    def download(self, destination=None, **kwargs):
        return fetch_sources.download_source(self.url, destination or self.destination,
                                             self.expected, 'fixture', **kwargs)

    def assert_no_partial_cache(self, destination=None):
        destination = destination or self.destination
        self.assertFalse(destination.exists())
        self.assertEqual(list(destination.parent.glob('.download-*')), [])

    def interrupted_response(self, error):
        response = mock.MagicMock()
        response.__enter__.return_value = response
        response.getheader.return_value = None
        response.read.side_effect = [b'partial source bytes', error]
        return response

    def test_transient_http_statuses_retry_and_redact_errors(self):
        for status in (429, 500, 502, 503, 504):
            with self.subTest(status=status):
                self.opener.reset_mock()
                self.sleep.reset_mock()
                failure = self.error(status)
                self.opener.side_effect = [failure, self.response()]
                destination = self.root / str(status) / 'source'
                self.assertEqual(self.download(destination), self.expected)
                self.assertEqual(destination.read_bytes(), self.payload)
                self.assertEqual(self.opener.call_count, 2)
                self.sleep.assert_called_once_with(2)
                self.assertTrue(failure.fp.closed)
                self.assertIn(f'component=fixture attempt=1/5 reason=HTTP {status}', self.log.getvalue())
                self.assertNotIn(self.secret, self.log.getvalue())
                for call in self.opener.call_args_list:
                    request = call.args[0]
                    self.assertEqual(request.full_url, self.url)
                    self.assertEqual(request.get_header('User-agent'), 'Oreach-media-source/1')
                    self.assertIsNone(request.get_header('Range'))
                    self.assertEqual(call.kwargs, {'timeout': 180})
        self.assertIsInstance(self.builder.call_args.args[0], fetch_sources.HTTPSRedirect)

    def test_four_502_then_success_uses_bounded_backoff(self):
        self.opener.side_effect = [self.error(502) for _ in range(4)] + [self.response()]
        self.assertEqual(self.download(), self.expected)
        self.assertEqual(self.opener.call_count, 5)
        self.assertEqual(self.sleep.call_args_list, [mock.call(n) for n in (2, 4, 8, 16)])
        self.assertIn('来源下载已校验：component=fixture attempt=5/5', self.log.getvalue())

    def test_exhausted_502_fails_without_cache_or_secret(self):
        self.opener.side_effect = [self.error(502) for _ in range(5)]
        with self.assertRaisesRegex(RuntimeError, 'attempt=5/5 reason=HTTP 502') as caught:
            self.download()
        self.assertEqual(self.opener.call_count, 5)
        self.assertEqual(self.sleep.call_count, 4)
        self.assert_no_partial_cache()
        self.assertNotIn(self.secret, str(caught.exception) + self.log.getvalue())
        self.assertNotIn('已校验', self.log.getvalue())

    def test_nonretryable_http_statuses_fail_immediately(self):
        for status in (400, 401, 403, 404):
            with self.subTest(status=status):
                self.opener.reset_mock()
                self.opener.side_effect = [self.error(status), self.response()]
                with self.assertRaisesRegex(RuntimeError, f'attempt=1/5 reason=HTTP {status}'):
                    self.download()
                self.opener.assert_called_once()
                self.sleep.assert_not_called()
                self.assert_no_partial_cache()

    def test_connection_open_failures_retry(self):
        failures = [TimeoutError(self.secret), urllib.error.URLError(TimeoutError(self.secret)),
                    urllib.error.URLError(ConnectionResetError(self.secret)),
                    urllib.error.URLError(socket.gaierror(socket.EAI_AGAIN, self.secret))]
        for index, failure in enumerate(failures):
            with self.subTest(failure=type(failure).__name__):
                self.opener.reset_mock()
                self.sleep.reset_mock()
                self.opener.side_effect = [failure, self.response()]
                self.assertEqual(self.download(self.root / f'connection-{index}'), self.expected)
                self.assertEqual(self.opener.call_count, 2)
                self.sleep.assert_called_once_with(2)
                self.assertNotIn(self.secret, self.log.getvalue())

    def test_certificate_and_permanent_dns_errors_do_not_retry(self):
        for failure in (ssl.SSLCertVerificationError(self.secret), socket.gaierror(socket.EAI_NONAME, self.secret)):
            with self.subTest(failure=type(failure).__name__):
                self.opener.reset_mock()
                self.opener.side_effect = [urllib.error.URLError(failure), self.response()]
                with self.assertRaisesRegex(RuntimeError, type(failure).__name__):
                    self.download()
                self.opener.assert_called_once()
                self.sleep.assert_not_called()
                self.assert_no_partial_cache()

    def test_interrupted_body_discards_partial_file_before_retry(self):
        failures = [ConnectionResetError(self.secret), TimeoutError(self.secret),
                    http.client.RemoteDisconnected(self.secret), ssl.SSLEOFError(self.secret)]
        for index, failure in enumerate(failures):
            with self.subTest(failure=type(failure).__name__):
                destination = self.root / f'interrupted-{index}' / 'source'
                self.opener.reset_mock()
                self.sleep.reset_mock()
                self.sleep.side_effect = lambda seconds: self.assert_no_partial_cache(destination)
                self.opener.side_effect = [self.interrupted_response(failure), self.response()]
                self.assertEqual(self.download(destination), self.expected)
                self.assertEqual(destination.read_bytes(), self.payload)
                self.assertEqual(self.opener.call_count, 2)
                self.sleep.assert_called_once_with(2)

    def test_interrupted_body_exhaustion_leaves_no_cache(self):
        self.opener.side_effect = [self.interrupted_response(ConnectionResetError()) for _ in range(5)]
        self.sleep.side_effect = lambda seconds: self.assert_no_partial_cache()
        with self.assertRaisesRegex(RuntimeError, 'attempt=5/5 reason=ConnectionResetError'):
            self.download()
        self.assertEqual(self.opener.call_count, 5)
        self.assert_no_partial_cache()

    def test_content_length_short_read_retries(self):
        headers = f'Content-Length: {len(self.payload)}\r\n'.encode()
        self.opener.side_effect = [self.response(self.payload[:5], headers), self.response(headers=headers)]
        self.sleep.side_effect = lambda seconds: self.assert_no_partial_cache()
        self.assertEqual(self.download(), self.expected)
        self.assertEqual(self.opener.call_count, 2)
        self.assertEqual(self.destination.read_bytes(), self.payload)
        self.assertIn('reason=IncompleteRead', self.log.getvalue())

    def test_chunked_premature_eof_retries(self):
        partial = self.response(b'5\r\nshort\r\n', b'Transfer-Encoding: chunked\r\n')
        self.opener.side_effect = [partial, self.response()]
        self.assertEqual(self.download(), self.expected)
        self.assertEqual(self.opener.call_count, 2)
        self.assertIn('reason=IncompleteRead', self.log.getvalue())

    def test_missing_content_length_still_requires_full_hash(self):
        self.opener.side_effect = [self.response(self.payload[:5]), self.response()]
        with self.assertRaisesRegex(ValueError, 'SHA256 不匹配'):
            self.download()
        self.opener.assert_called_once()
        self.sleep.assert_not_called()
        self.assert_no_partial_cache()

    def test_full_body_hash_mismatch_fails_without_retry(self):
        wrong = b'tampered source'
        self.opener.side_effect = [self.response(wrong, f'Content-Length: {len(wrong)}\r\n'.encode())]
        with self.assertRaisesRegex(ValueError, 'SHA256 不匹配'):
            self.download()
        self.opener.assert_called_once()
        self.sleep.assert_not_called()
        self.assert_no_partial_cache()

    def test_existing_cache_is_revalidated_without_network(self):
        self.destination.parent.mkdir()
        self.destination.write_bytes(self.payload)
        self.assertEqual(self.download(), self.expected)
        self.destination.write_bytes(b'corrupt cache')
        with self.assertRaisesRegex(ValueError, '缓存哈希不匹配'):
            self.download()
        self.assertEqual(self.destination.read_bytes(), b'corrupt cache')
        self.builder.assert_not_called()
        self.sleep.assert_not_called()

    def test_insecure_urls_and_redirects_remain_rejected(self):
        for url in ('http://example.test/source', 'https://user:password@example.test/source'):
            with self.subTest(url=url), self.assertRaises(ValueError):
                fetch_sources.download_source(url, self.destination, self.expected, 'fixture')
        self.builder.assert_not_called()
        with self.assertRaises(ValueError):
            fetch_sources.HTTPSRedirect().redirect_request(
                urllib.request.Request(self.url), None, 302, 'Found', {}, 'http://example.test/source')
        self.assert_no_partial_cache()

    def test_size_limit_and_disk_errors_do_not_retry(self):
        self.opener.side_effect = [self.response()]
        with self.assertRaisesRegex(ValueError, '下载超过限制'):
            self.download(max_bytes=3)
        self.opener.assert_called_once()
        self.assert_no_partial_cache()
        self.opener.reset_mock()
        self.opener.side_effect = [self.response()]
        with mock.patch('fetch_sources.os.replace', side_effect=PermissionError(self.secret)):
            with self.assertRaisesRegex(RuntimeError, 'attempt=1/5 reason=PermissionError'):
                self.download()
        self.opener.assert_called_once()
        self.sleep.assert_not_called()
        self.assert_no_partial_cache()

    def source_fixture(self, kind):
        package = {'id': 'fixture', 'source_subdir': 'fixture', 'source_kind': kind,
                   'gitlinks': [], 'required_files': ['LICENSE'], 'license_files': ['LICENSE'], 'patch_series': []}
        if kind == 'git-files':
            blob = hashlib.sha1(b'blob ' + str(len(self.payload)).encode() + b'\0' + self.payload).hexdigest()
            package['files'] = [{'path': 'LICENSE', 'url': self.url, 'sha256': self.expected, 'git_blob_sha1': blob}]
            body = self.payload
        else:
            stream = io.BytesIO()
            with tarfile.open(fileobj=stream, mode='w:gz') as archive:
                member = tarfile.TarInfo('fixture/LICENSE')
                member.size = len(self.payload)
                archive.addfile(member, io.BytesIO(self.payload))
            body = stream.getvalue()
            package.update(archive_url=self.url, archive_sha256=hashlib.sha256(body).hexdigest())
        lock = {'_sha256': hashlib.sha256(b'{}').hexdigest(), 'packages': [package]}
        lock_path = self.root / 'lock.json'
        lock_path.write_bytes(b'{}')
        return lock, lock_path, body

    def test_archive_and_git_file_fetch_retry_then_verify_output(self):
        for kind in ('release-archive', 'git-files'):
            with self.subTest(kind=kind):
                lock, lock_path, body = self.source_fixture(kind)
                output = self.root / kind / 'output'
                self.opener.reset_mock()
                self.opener.side_effect = [self.error(502), self.response(body)]
                with mock.patch('fetch_sources.load_lock', return_value=lock):
                    ledger = fetch_sources.fetch(lock_path, output)
                    self.assertEqual(ledger['packages'], lock['packages'])
                    self.assertEqual(fetch_sources.verify_tree(lock, output), ledger)
                    source = output / 'sources/fixture/LICENSE'
                    self.assertEqual(source.read_bytes(), self.payload)
                    self.assertEqual(self.opener.call_count, 2)
                    self.assertEqual(fetch_sources.fetch(lock_path, output), ledger)
                    source.write_bytes(b'changed')
                    with self.assertRaisesRegex(ValueError, '源码快照发生变化'):
                        fetch_sources.fetch(lock_path, output)
                    self.assertEqual(self.opener.call_count, 2)
                self.assertEqual(list(output.parent.glob('.media-fetch-*')), [])
                self.assertIn('component=fixture/LICENSE' if kind == 'git-files' else 'component=fixture attempt=',
                              self.log.getvalue())

    def test_failed_cli_fetch_never_reports_success(self):
        lock, lock_path, _ = self.source_fixture('release-archive')
        output = self.root / 'output'
        self.opener.side_effect = [self.error(502) for _ in range(5)]
        args = ['fetch_sources.py', '--lock', str(lock_path), '--output', str(output), '--verify', '--locked']
        with mock.patch('fetch_sources.load_lock', return_value=lock), mock.patch.object(sys, 'argv', args), \
             contextlib.redirect_stdout(io.StringIO()) as stdout:
            with self.assertRaisesRegex(RuntimeError, 'attempt=5/5 reason=HTTP 502'):
                fetch_sources.main()
        self.assertEqual(stdout.getvalue(), '')
        self.assertFalse(output.exists())
        self.assertEqual(list(self.root.glob('.media-fetch-*')), [])
        self.assertEqual(list((self.root / 'media-download-cache').iterdir()), [])
        self.assertEqual(self.opener.call_count, 5)

    def test_git_blob_hash_mismatch_is_still_rejected(self):
        lock, lock_path, body = self.source_fixture('git-files')
        lock['packages'][0]['files'][0]['git_blob_sha1'] = '0' * 40
        self.opener.side_effect = [self.response(body)]
        output = self.root / 'output'
        with mock.patch('fetch_sources.load_lock', return_value=lock):
            with self.assertRaisesRegex(ValueError, 'Git blob 不匹配'):
                fetch_sources.fetch(lock_path, output)
        self.assertFalse(output.exists())
        self.assertEqual(list(self.root.glob('.media-fetch-*')), [])
        self.opener.assert_called_once()
        self.sleep.assert_not_called()


if __name__ == '__main__':
    unittest.main(verbosity=2)
