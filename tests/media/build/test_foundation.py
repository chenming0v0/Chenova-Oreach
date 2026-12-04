# SPDX-License-Identifier: AGPL-3.0-only
"""纯 Python 回归：下载、解包、补丁、快照和归档；不启动本机构建。"""
import ast
import hashlib
import io
import json
import os
import struct
import zlib
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
from unittest import mock
import zipfile

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
from archive_io import download, extract_tar, inventory, sha256, verify_inventory, zip_tree
from patches import apply_patch
from cmake_sources import prepare_cpm
from provenance import require_cloud_windows
from windows_dependencies import validate_source_archive
from source_lock import load_lock
from test_windows_licenses import check_file_fixtures
from test_fetch_sources import SourceDownloadTests


class FoundationTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def archive(self, members):
        archive = self.root / 'source.tar.gz'
        with tarfile.open(archive, 'w:gz') as tar:
            for name, content, kind in members:
                info = tarfile.TarInfo(name)
                if kind == 'file':
                    info.size = len(content); tar.addfile(info, io.BytesIO(content))
                elif kind in ('sym', 'hard'):
                    info.type = tarfile.SYMTYPE if kind == 'sym' else tarfile.LNKTYPE
                    info.linkname = content; tar.addfile(info)
                elif kind == 'dir':
                    info.type = tarfile.DIRTYPE; tar.addfile(info)
                else:
                    info.type = tarfile.FIFOTYPE; tar.addfile(info)
        return archive

    def test_reject_traversal_absolute_ads_and_backslash(self):
        for name in ['root/../outside', '/root/file', 'C:/evil', 'root/x:stream', 'root\\evil', 'root/NUL.txt']:
            with self.subTest(name=name), self.assertRaises(ValueError):
                extract_tar(self.archive([(name, b'x', 'file')]), self.root / 'out')
            self.assertFalse((self.root / 'out').exists())

    def test_links_and_special_files_do_not_escape(self):
        for members in [[('root/x', '../outside', 'sym')], [('root/x', '/outside', 'hard')],
                        [('root/x', b'', 'fifo')], [('root/dir', 'file', 'sym'), ('root/dir/x', b'x', 'file')]]:
            with self.subTest(members=members), self.assertRaises(ValueError):
                extract_tar(self.archive(members), self.root / 'out')
            self.assertFalse((self.root / 'out').exists())

    def test_duplicate_case_collision(self):
        for name in ['root/a', 'root/A']:
            with self.subTest(name=name), self.assertRaises(ValueError):
                extract_tar(self.archive([('root/a', b'a', 'file'), (name, b'b', 'file')]), self.root / 'out')

    def test_internal_links_are_materialized_and_hidden_files_kept(self):
        archive = self.archive([('root/.gitmodules', b'gitlink', 'file'), ('root/src/a', b'code', 'file'),
                                ('root/src/b', 'a', 'sym'), ('root/src/c', 'root/src/a', 'hard')])
        out = self.root / 'out'; extract_tar(archive, out)
        self.assertEqual((out / 'src/b').read_bytes(), b'code')
        self.assertFalse((out / 'src/b').is_symlink())
        zip_tree(out, self.root / 'bundle.zip')
        with zipfile.ZipFile(self.root / 'bundle.zip') as z:
            self.assertEqual(z.read('.gitmodules'), b'gitlink')

    def test_internal_directory_link_and_cycle(self):
        archive = self.archive([('root/java', b'', 'dir'), ('root/java/A.java', b'java', 'file'),
                                ('root/app', b'', 'dir'), ('root/app/java', '../java', 'sym')])
        extract_tar(archive, self.root / 'out')
        self.assertEqual((self.root / 'out/app/java/A.java').read_bytes(), b'java')
        archive = self.archive([('root/dir', b'', 'dir'), ('root/dir/loop', '.', 'sym')])
        with self.assertRaises(ValueError): extract_tar(archive, self.root / 'cycle')
        self.assertFalse((self.root / 'cycle').exists())

    def test_existing_output_and_empty_archive_fail(self):
        out = self.root / 'out'; out.mkdir()
        with self.assertRaises(ValueError): extract_tar(self.archive([('root/a', b'a', 'file')]), out)
        with self.assertRaises(ValueError): zip_tree(out, self.root / 'empty.zip')
        with self.assertRaises(ValueError): zip_tree(out, out / 'nested.zip')

    def test_excluded_sources_never_materialize(self):
        archive = self.archive([('root/LICENSE', b'MIT', 'file'), ('root/driver/source.c', b'SAL', 'file')])
        out = self.root / 'out'; extract_tar(archive, out, exclude=['driver'])
        self.assertFalse((out / 'driver').exists())
        self.assertEqual((out / 'LICENSE').read_bytes(), b'MIT')

    def test_download_hash_mismatch_never_publishes(self):
        dest = self.root / 'archive'
        response = io.BytesIO(b'wrong')
        with mock.patch('urllib.request.build_opener') as opener:
            opener.return_value.open.return_value = response
            with self.assertRaises(ValueError): download('https://example.test/archive', dest, '0' * 64)
        self.assertFalse(dest.exists())
        self.assertEqual(list(self.root.glob('.download-*')), [])
        dest.write_bytes(b'wrong')
        with self.assertRaises(ValueError): download('https://example.test/archive', dest, '0' * 64)
        with self.assertRaises(ValueError): download('http://example.test/archive', dest)

    def test_snapshot_detects_stale_or_modified_source(self):
        (self.root / 'a').write_text('a')
        records = inventory(self.root); verify_inventory(self.root, records)
        (self.root / 'a').write_text('modified')
        with self.assertRaises(ValueError): verify_inventory(self.root, records)

    def test_patch_context_failure_is_atomic(self):
        (self.root / 'a').write_text('before\n', newline='\n')
        patch = self.root / 'test.patch'
        patch.write_text('--- a/a\n+++ b/a\n@@ -1 +1 @@\n-before\n+after\n--- a/missing\n+++ b/missing\n@@ -1 +1 @@\n-x\n+y\n', newline='\n')
        with self.assertRaises(FileNotFoundError): apply_patch(self.root, patch, sha256(patch))
        self.assertEqual((self.root / 'a').read_text(), 'before\n')
        patch.write_text('--- a/a\n+++ b/a\n@@ -1 +1 @@\n-wrong\n+after\n', newline='\n')
        with self.assertRaises(ValueError): apply_patch(self.root, patch, sha256(patch))
        self.assertEqual((self.root / 'a').read_text(), 'before\n')

    def test_patch_apply_and_reject_double_application(self):
        (self.root / 'a').write_bytes(b'before\n')
        patch = self.root / 'test.patch'
        patch.write_bytes(b'--- a/a\n+++ b/a\n@@ -1 +1 @@\n-before\n+after\n')
        apply_patch(self.root, patch, sha256(patch))
        self.assertEqual((self.root / 'a').read_bytes(), b'after\n')
        with self.assertRaises(ValueError): apply_patch(self.root, patch, sha256(patch))

    def test_local_build_guard(self):
        with mock.patch.dict(os.environ, {'GITHUB_ACTIONS': 'false'}):
            with self.assertRaises(RuntimeError): require_cloud_windows()

    def test_cpm_local_rewrite_preserves_download_only(self):
        for name in ['sunshine', 'build-deps']:
            (self.root / name).mkdir()
        (self.root / 'sunshine/package-lock.cmake').write_text('CPMDeclarePackage(build_deps\n NAME build_deps\n GIT_REPOSITORY https://example.test/floating.git\n DOWNLOAD_ONLY YES\n)\n')
        (self.root / 'build-deps/package-lock.cmake').write_text('# no more packages\n')
        logs = self.root / 'logs'; logs.mkdir()
        lock = {'packages': [{'id': 'build-deps', 'cpm_name': 'build_deps', 'source_subdir': 'build-deps'}]}
        prepare_cpm(lock, self.root, logs)
        text = (self.root / 'sunshine/package-lock.cmake').read_text()
        self.assertIn('DOWNLOAD_ONLY YES', text)
        self.assertIn('SOURCE_DIR', text)
        self.assertNotIn('GIT_REPOSITORY', text)

    def test_patch_deleted_text_that_resembles_file_header(self):
        (self.root / 'a').write_bytes(b'-- old\n')
        patch = self.root / 'test.patch'
        patch.write_bytes(b'--- a/a\n+++ b/a\n@@ -1 +1 @@\n--- old\n+new\n')
        apply_patch(self.root, patch, sha256(patch))
        self.assertEqual((self.root / 'a').read_bytes(), b'new\n')

    def test_windows_license_file_fixtures(self):
        check_file_fixtures(self.root / 'windows-licenses')

    def test_source_archive_validates_git_mirror_pack_and_head(self):
        blob = b'test'
        oid = hashlib.sha1(b'blob 4\0' + blob).digest()
        entry = b'\x34' + zlib.compress(blob)
        body = b'PACK' + struct.pack('>II', 2, 1) + entry
        pack_checksum = hashlib.sha1(body).digest()
        pack = body + pack_checksum
        fanout = b''.join(struct.pack('>I', int(oid[0] <= bucket)) for bucket in range(256))
        idx_body = (b'\xfftOc' + struct.pack('>I', 2) + fanout + oid +
                    struct.pack('>I', zlib.crc32(entry) & 0xffffffff) + struct.pack('>I', 12) + pack_checksum)
        index = idx_body + hashlib.sha1(idx_body).digest()

        def make_archive(target, head=oid.hex(), damaged=False):
            files = [
                ('root/PKGBUILD', b'pkgname=fixture\n'),
                ('root/repository/config', b'[core]\n\tbare = true\n'),
                ('root/repository/HEAD', b'ref: refs/heads/main\n'),
                ('root/repository/packed-refs', f'{head} refs/heads/main\n'.encode()),
                ('root/repository/objects/pack/pack-fixture.pack', pack[:-1] + bytes([pack[-1] ^ 1]) if damaged else pack),
                ('root/repository/objects/pack/pack-fixture.idx', index),
            ]
            with tarfile.open(target, 'w:gz') as tar:
                for name, content in files:
                    info = tarfile.TarInfo(name); info.size = len(content); tar.addfile(info, io.BytesIO(content))
            return target

        good = make_archive(self.root / 'git-mirror.tar.gz')
        validate_source_archive(good)
        bad_pack = make_archive(self.root / 'git-mirror-bad-pack.tar.gz', damaged=True)
        with self.assertRaises(ValueError): validate_source_archive(bad_pack)
        bad_ref = make_archive(self.root / 'git-mirror-bad-ref.tar.gz', head='0' * 40)
        with self.assertRaises(ValueError): validate_source_archive(bad_ref)

    def test_python_syntax_and_lock(self):
        for file in (REPO / 'scripts/media').glob('*.py'):
            ast.parse(file.read_text(encoding='utf-8'), filename=str(file))
        lock = load_lock()
        packages = {p['id']: p for p in lock['packages']}
        self.assertEqual(packages['sunshine']['revision'], '738edb646494753fed1a4e4155389ae8e6e11fba')
        self.assertNotEqual(packages['sunshine-common-c']['revision'], packages['moonlight-common-c']['revision'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
