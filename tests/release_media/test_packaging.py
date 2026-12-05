# SPDX-License-Identifier: AGPL-3.0-only
"""只操作临时文件的发布回归；不编译、不装载DLL、不运行应用。"""
import copy
import importlib.util
import json
import os
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / 'scripts/release_media'))
from common import dump, file_map, match_identity, normalize_zip_mtimes, release_status, seal, sha256, unzip, verify_tree, zip_tree
from bundles import locked_windows
from producer import validate_run
from acceptance import MEDIA_CASES, OTHER_CASES, verify_acceptance
from elf import details
from native_contract import require_exports
from materials import verify_sources
from windows import REQUIRED_SOURCES, verify_compliance, verify_layout, verify_packaged


def put(path, data=b'fixture'):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    return path


def elf_fixture(soname='liboreach_tsnet.so', code=b'code'):
    data = bytearray(2048)
    data[:7] = b'\x7fELF\x02\x01\x01'
    struct.pack_into('<HHI', data, 16, 3, 62, 1)
    struct.pack_into('<QQQ', data, 24, 0, 64, 1600)
    struct.pack_into('<HHHHHH', data, 52, 64, 56, 2, 64, 3, 0)
    struct.pack_into('<IIQQQQQQ', data, 64, 1, 5, 0, 0, 0, 1500, 1500, 16384)
    struct.pack_into('<IIQQQQQQ', data, 120, 2, 4, 256, 256, 0, 64, 64, 8)
    pool = b'\0' + soname.encode() + b'\0oreach_tsnet_abi_version\0'
    struct.pack_into('<qQqQqQqQ', data, 256, 5, 400, 10, len(pool), 14, 1, 0, 0)
    data[400:400+len(pool)] = pool
    data[600:600+len(code)] = code
    struct.pack_into('<IIQQQQIIQQ', data, 1664, 0, 3, 2, 400, 400, len(pool), 0, 0, 1, 0)
    struct.pack_into('<IIQQQQIIQQ', data, 1728, 0, 11, 2, 800, 800, 24, 1, 0, 8, 24)
    struct.pack_into('<IBBHQQ', data, 800, len(soname)+2, 0x12, 0, 1, 600, len(code))
    return bytes(data)


class PackagingTests(unittest.TestCase):
    def setUp(self):
        parent = Path(os.environ['RELEASE_FIXTURE_ROOT'])
        parent.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(dir=parent)
        self.root = Path(self.temp.name)
        self.expected = dict(repository='chenming0v0/Chenova-Oreach', source_sha='a'*40,
                             run_id='123', run_attempt='2', lock_sha256='b'*64)

    def tearDown(self):
        self.temp.cleanup()

    def test_exact_hash_set_and_hidden_files(self):
        put(self.root / '.hidden/source', b'good')
        seal(self.root)
        verify_tree(self.root)
        put(self.root / '.hidden/source', b'bad')
        with self.assertRaises(ValueError): verify_tree(self.root)
        seal(self.root)
        put(self.root / 'unexpected')
        with self.assertRaises(ValueError): verify_tree(self.root)

    def test_zip_tree_requires_1980_timestamps_and_normalization_fixes_them(self):
        # 上游归档可能带1970 mtime；zip_tree默认拒绝，归档前必须钳到ZIP可表示时间。
        root = self.root / 'sources'
        path = put(root / 'epoch.txt', b'x')
        os.utime(path, (0, 0))
        with self.assertRaises(ValueError):
            zip_tree(root, self.root / 'sources.zip')
        normalize_zip_mtimes(root)
        self.assertGreaterEqual(path.stat().st_mtime, 315532800)
        zip_tree(root, self.root / 'sources-ok.zip')
        with zipfile.ZipFile(self.root / 'sources-ok.zip') as archive:
            self.assertEqual(archive.namelist(), ['epoch.txt'])

    def test_missing_and_duplicate_manifest(self):
        put(self.root / 'runtime.dll')
        seal(self.root)
        text = (self.root / 'SHA256SUMS').read_text()
        (self.root / 'SHA256SUMS').write_text(text + text)
        with self.assertRaises(ValueError): verify_tree(self.root)
        (self.root / 'SHA256SUMS').write_text(text)
        (self.root / 'runtime.dll').unlink()
        with self.assertRaises(ValueError): verify_tree(self.root)

    def test_nested_checksums_are_covered(self):
        put(self.root / 'nested/source')
        seal(self.root / 'nested')
        seal(self.root)
        verify_tree(self.root)
        (self.root / 'nested/SHA256SUMS').write_text('tampered')
        with self.assertRaises(ValueError): verify_tree(self.root)

    def test_zip_traversal_case_collision_and_symlink(self):
        for index, names in enumerate((['../escape'], ['a.dll','A.dll'], ['C:/escape'])):
            archive = self.root / f'bad{index}.zip'
            with zipfile.ZipFile(archive,'w') as z:
                for name in names: z.writestr(name,b'x')
            with self.assertRaises(ValueError): unzip(archive,self.root/f'out{index}')
            self.assertFalse((self.root/f'out{index}').exists())
        archive = self.root / 'backslash.zip'
        with zipfile.ZipFile(archive, 'w') as z: z.writestr('a/b', b'x')
        archive.write_bytes(archive.read_bytes().replace(b'a/b', b'a\\b'))
        with self.assertRaises(ValueError): unzip(archive, self.root / 'out-backslash')
        archive = self.root / 'link.zip'
        with zipfile.ZipFile(archive,'w') as z:
            entry = zipfile.ZipInfo('link'); entry.external_attr = 0o120777 << 16
            z.writestr(entry, 'target')
        with self.assertRaises(ValueError): unzip(archive,self.root/'out-link')

    def test_good_archive_roundtrip(self):
        archive = self.root/'good.zip'
        with zipfile.ZipFile(archive,'w') as z: z.writestr('.hidden/a','content')
        unzip(archive,self.root/'out')
        self.assertEqual((self.root/'out/.hidden/a').read_text(),'content')

    def test_identity_rejects_old_sha_attempt_lock(self):
        match_identity(self.expected,self.expected)
        for key in self.expected:
            bad = dict(self.expected); bad[key] = 'different'
            with self.assertRaises(ValueError): match_identity(bad,self.expected)

    def test_producer_rest_identity(self):
        run = dict(id=123,run_attempt=2,head_sha='a'*40,status='completed',
                   repository={'full_name':self.expected['repository']},
                   head_repository={'full_name':self.expected['repository']},head_branch='dev',
                   path='.github/workflows/media-control2.yml',event='workflow_dispatch')
        with patch('producer.identity', return_value=self.expected):
            validate_run(run,123,2,'media-control2.yml')
            for key,value in [('head_sha','c'*40),('run_attempt',1),('head_branch','poor-main'),
                              ('path','.github/workflows/other.yml')]:
                bad=copy.deepcopy(run);bad[key]=value
                with self.assertRaises(ValueError):validate_run(bad,123,2,'media-control2.yml')

    def test_windows_bootstrap_is_not_publishable(self):
        dump(self.root/'BUILD-INFO.json',{'dependency_lock_mode':'bootstrap-review-required'})
        dump(self.root/'windows-expanded-lock.json',{'mode':'bootstrap-review-required','packages':[{}]})
        with self.assertRaises(ValueError):locked_windows(self.root)
        locked_windows(self.root,allow_bootstrap=True)
        dump(self.root/'windows-expanded-lock.json',{'mode':'locked','packages':[{}]})
        with self.assertRaises(ValueError):locked_windows(self.root,allow_bootstrap=True)
        with patch.dict(os.environ,{'OREACH_RELEASE_PREVIEW':'1'}):
            locked_windows(self.root)
            self.assertEqual(release_status(),'preview')
        self.assertEqual(release_status(),'candidate')
        dump(self.root/'BUILD-INFO.json',{'dependency_lock_mode':'locked'})
        dump(self.root/'windows-expanded-lock.json',{'mode':'locked','packages':[{}]})
        locked_windows(self.root)

    def test_preview_producer_must_be_ancestor_with_same_native_inputs(self):
        run = dict(id=123,run_attempt=2,head_sha='c'*40,status='completed',
                   repository={'full_name':self.expected['repository']},
                   head_repository={'full_name':self.expected['repository']},head_branch='dev',
                   path='.github/workflows/media-control2.yml',event='push')
        ahead=dict(status='ahead', files=[
            {'filename': 'scripts/release_media/preview.py'},
            {'filename': 'engine/media-transport/src/tcp_proxy.rs'},
            {'filename': 'engine/core/src/devices.rs'},
            {'filename': 'engine/tunnel/src/types.rs'},
        ])
        with patch('producer.identity', side_effect=lambda *a: dict(self.expected)):
            with self.assertRaises(ValueError):validate_run(run,123,2,'media-control2.yml')
            with patch('producer.api', return_value=ahead):
                self.assertEqual(validate_run(run,123,2,'media-control2.yml',ancestor=True)['source_sha'],'c'*40)
            for bad in (
                dict(ahead, status='diverged'),
                dict(ahead, files=[{'filename': 'engine/ffi/src/lib.rs'}]),
                dict(ahead, files=[{'filename': 'engine/core/build.rs'}]),
                dict(ahead, files=[{'filename': 'engine/core/src/adapter.c'}]),
                dict(ahead, files=[{'filename': 'engine/media-transport/Cargo.toml'}]),
                dict(ahead, files=[{'filename': 'engine/media-transport/src/adapter.c'}]),
                dict(ahead, files=[{
                    'filename': 'engine/media-transport/src/renamed.rs',
                    'previous_filename': 'engine/ffi/src/lib.rs',
                }]),
            ):
                with patch('producer.api', return_value=bad):
                    with self.assertRaises(ValueError):validate_run(run,123,2,'media-control2.yml',ancestor=True)

    def sources(self):
        repository=self.root/'repo'; folder=self.root/'sources'
        lock={'packages':[{'id':'upstream','source_subdir':'upstream','license_files':['LICENSE']}]}
        dump(repository/'third_party/media/upstreams.lock.json',lock)
        expected=dict(self.expected,lock_sha256=sha256(repository/'third_party/media/upstreams.lock.json'))
        staging=self.root/'tree'
        put(staging/'upstream/upstream/main.c',b'int code;')
        put(staging/'licenses/upstream/LICENSE',b'license')
        put(staging/'upstreams.lock.json',(repository/'third_party/media/upstreams.lock.json').read_bytes())
        dump(staging/'BUILD-INFO.json',expected)
        ledger=[{'path':name,'sha256':digest,'size':(staging/name).stat().st_size} for name,digest in file_map(staging).items()]
        dump(staging/'file-manifest.json',ledger)
        folder.mkdir()
        with zipfile.ZipFile(folder/'media-sources.zip','w') as z:
            for p in staging.rglob('*'):
                if p.is_file():z.write(p,p.relative_to(staging).as_posix())
        dump(folder/'BUILD-INFO.json',expected)
        seal(folder)
        return repository, folder, expected

    def test_complete_sources_verified_and_missing_rejected(self):
        repo,folder,expected=self.sources()
        with patch('materials.REPO',repo):
            verify_sources(folder,expected)
            with zipfile.ZipFile(folder/'media-sources.zip') as z: files={n:z.read(n) for n in z.namelist()}
            del files['upstream/upstream/main.c']
            with zipfile.ZipFile(folder/'media-sources.zip','w') as z:
                for n,b in files.items():z.writestr(n,b)
            seal(folder)
            with self.assertRaises(ValueError):verify_sources(folder,expected)

    def test_elf_soname_and_visible_exports(self):
        raw = elf_fixture()
        record = details(raw)
        self.assertEqual(record['soname'], 'liboreach_tsnet.so')
        self.assertIn('oreach_tsnet_abi_version', record['exports'])
        with self.assertRaisesRegex(ValueError, 'ELF64'):
            details(b'not an ELF library')
        with self.assertRaisesRegex(ValueError, 'oreach_tsnet_call'):
            require_exports(record['soname'], record['exports'])

    def windows_fixture(self):
        for name in ('oreach_engine.dll','oreach_media_client.dll','oreach_windows_media.dll','oreach_tsnet.dll',
                     'avcodec-1.dll','avutil-1.dll','swresample-1.dll','swscale-1.dll','libopus-0.dll','SDL2.dll'):
            put(self.root/'native'/name)
        sunshine=self.root/'media/sunshine'
        for name in ('sunshine.exe','assets/web/index.html','assets/shaders/a','LICENSE.Sunshine','zlib1.dll'):
            put(sunshine/name)
        dump(sunshine/'oreach-host-build.json',dict(integration=3,revision='738edb646494753fed1a4e4155389ae8e6e11fba'))
        dump(self.root/'oreach-platform.json',dict(schema_version=1,tailscale={'enabled':True}))
        sources = {}
        for name in ('clients/media-sources.zip', 'sunshine/media-sources.zip', 'tsnet/go-sources.zip',
                     'clients/media-sbom.spdx.json', 'sunshine/media-sbom.spdx.json',
                     'rust/rust-sources.zip', 'oreach-source.zip'):
            sources[name] = sha256(put(self.root/'media-compliance'/name))
        self.manifest = dict(self.expected, correspondingSources=sources)
        dump(self.root/'release-media.json', self.manifest)

    def test_windows_requires_each_runtime_and_declared_source(self):
        self.windows_fixture()
        self.assertEqual(verify_packaged(self.root), self.manifest)
        # 运行镜像必须完整；对应源码不进镜像，只在发布清单中声明并由发行目录交付。
        for path in sorted((self.root / 'native').glob('*.dll')):
            with self.subTest(path=path.relative_to(self.root)):
                path.unlink()
                with self.assertRaises(ValueError):
                    verify_packaged(self.root)
                put(path)
        for name in REQUIRED_SOURCES:
            with self.subTest(missing=name):
                changed = copy.deepcopy(self.manifest)
                del changed['correspondingSources'][name]
                dump(self.root/'release-media.json', changed)
                with self.assertRaisesRegex(ValueError, '缺少对应源码声明'):
                    verify_packaged(self.root)
        dump(self.root/'release-media.json', self.manifest)

    def test_windows_image_must_match_declared_files(self):
        self.windows_fixture()
        changed = copy.deepcopy(self.manifest)
        changed['files'] = {'ghost.bin': 'f' * 64}
        dump(self.root/'release-media.json', changed)
        with self.assertRaisesRegex(ValueError, '镜像实体与发布清单不符'):
            verify_packaged(self.root)

    def test_windows_distribution_requires_complete_sources(self):
        materials = self.root / 'dist/media-compliance'
        files = {name: sha256(put(materials / name)) for name in REQUIRED_SOURCES}
        dump(materials / 'COMPLIANCE.json', dict(files=files))
        verify_compliance(materials)
        for name in REQUIRED_SOURCES:
            path = materials / name
            payload = path.read_bytes()
            path.unlink()
            with self.subTest(missing=name), self.assertRaisesRegex(ValueError, '缺少完整对应源码'):
                verify_compliance(materials)
            put(path, payload)
        (materials / REQUIRED_SOURCES[0]).write_bytes(b'tampered')
        with self.assertRaisesRegex(ValueError, '清单与发行实体不符'):
            verify_compliance(materials)

    def test_windows_rejects_old_integration_and_wrong_revision(self):
        self.windows_fixture()
        marker_path = self.root/'media/sunshine/oreach-host-build.json'
        original = json.loads(marker_path.read_text(encoding='utf-8'))
        for field, value in (('integration', 1), ('integration', 2),
                             ('revision', '0'*40)):
            changed = dict(original); changed[field] = value
            dump(marker_path, changed)
            with self.subTest(field=field, value=value), self.assertRaisesRegex(ValueError, 'Sunshine宿主兼容标记'):
                verify_layout(self.root)

    def test_driver_cannot_enter_per_user_image(self):
        self.windows_fixture()
        put(self.root/'media/sunshine/driver.cat')
        with self.assertRaises(ValueError):verify_layout(self.root)

    def acceptance(self):
        candidate=dict(self.expected,assets={'app.apk':'c'*64})
        evidence=put(self.root/'device/report.txt',b'fixture evidence, not a runtime result')
        cases={}
        for name in MEDIA_CASES|OTHER_CASES:
            case=dict(status='passed',evidence={'device/report.txt':sha256(evidence)})
            if name in MEDIA_CASES:
                case.update(entry='production-shared-route',duration_seconds=30,frames_presented=30,
                            audio_captured_frames=1,audio_played_frames=1,os_input_feedback=True,closed_and_released=True)
            cases[name]=case
        cases['android-api24'].update(api=24,page_size=4096,native_load=True)
        cases['android-api37-16k'].update(api=37,page_size=16384,native_load=True)
        cases['android-arm64-release-r8'].update(abi='arm64-v8a',variant='release',r8=True)
        cases['virtual-display-signed-device'].update(signature='trusted-production',device_tested=True,
                                                       admin_entry='separate-explicit-elevation')
        report=dict(self.expected,schema=1,status='passed',candidate=candidate,cases=cases)
        dump(self.root/'acceptance.json',report);seal(self.root)
        return candidate,report

    def test_acceptance_requires_actual_media_and_driver_fields(self):
        candidate,report=self.acceptance()
        verify_acceptance(self.root,candidate,self.expected)
        for mutation in ('audio','driver','case','hash'):
            bad=copy.deepcopy(report)
            if mutation=='audio':bad['cases']['windows-windows']['audio_played_frames']=0
            if mutation=='driver':bad['cases']['virtual-display-signed-device']['signature']='self-signed'
            if mutation=='case':del bad['cases']['android-arm64-release-r8']
            if mutation=='hash':bad['candidate']['assets']['app.apk']='d'*64
            dump(self.root/'acceptance.json',bad);seal(self.root)
            with self.assertRaises(ValueError):verify_acceptance(self.root,candidate,self.expected)


if __name__ == '__main__':
    unittest.main(verbosity=2)
