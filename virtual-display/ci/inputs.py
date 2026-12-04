# SPDX-License-Identifier: AGPL-3.0-only
"""原始输入审计与安全展开；本地只允许 --static，下载/构建路径由云端调用。"""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import struct
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]

def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()

def checked_archive(path, expected, destination=None):
    if digest(path) != expected:
        raise ValueError(f'hash mismatch: {path.name}')
    with zipfile.ZipFile(path) as archive:
        names = set()
        for item in archive.infolist():
            p = PurePosixPath(item.filename)
            if p.is_absolute() or '..' in p.parts or '\\' in item.filename or ':' in item.filename or ((item.external_attr >> 16) & 0o170000) == 0o120000:
                raise ValueError('unsafe archive member')
            if item.filename.casefold() in names:
                raise ValueError('duplicate archive member')
            names.add(item.filename.casefold())
        if destination:
            if destination.exists():
                raise ValueError(f'output must be new: {destination}')
            archive.extractall(destination)

def verify_source():
    lock = json.loads((ROOT / 'source-manifest.json').read_text('utf8'))
    source = lock['source']
    path = ROOT / source['vendored_archive']
    checked_archive(path, source['sha256'])
    with zipfile.ZipFile(path) as archive:
        actual = {n.split('/', 1)[1]: hashlib.sha256(archive.read(n)).hexdigest()
                  for n in archive.namelist() if not n.endswith('/')}
    expected = json.loads((ROOT / source['files_manifest']).read_text('utf8'))
    if actual != expected:
        raise ValueError('source file manifest mismatch')
    if '.gitmodules' in actual:
        raise ValueError('unresolved submodule manifest')
    return lock

def verify_package(path, lock):
    checked_archive(path, lock['package']['sha256'])
    with zipfile.ZipFile(path) as archive:
        files = {n: archive.read(n) for n in archive.namelist() if not n.endswith('/')}
    actual = {n: hashlib.sha256(b).hexdigest() for n, b in files.items()}
    if actual != lock['package']['files']:
        raise ValueError('driver package member mismatch')
    b = files['MttVDD.dll']; offset = struct.unpack_from('<I', b, 60)[0]
    if b[:2] != b'MZ' or b[offset:offset + 4] != b'PE\0\0' or struct.unpack_from('<H', b, offset + 4)[0] != 0x8664:
        raise ValueError('driver architecture must be amd64 (asset name is not architecture)')
    inf = files['MttVDD.inf'].decode('utf-16')
    for literal in ['NTamd64', 'Root\\MttVDD', 'IddCx0102', '11.30.4.434', 'CatalogFile=MttVDD.cat']:
        if literal not in inf:
            raise ValueError(f'INF contract missing: {literal}')
    return {'package_sha256': digest(path), 'architecture': 'amd64', 'files': actual,
            'signature_trust': 'requires_windows_verification', 'production_installable': False}

def fetch(url, path, expected):
    path.parent.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(url, timeout=120) as src, path.open('wb') as dst:
        shutil.copyfileobj(src, dst)
    if digest(path) != expected:
        raise ValueError(f'download hash mismatch: {path.name}')

def cloud():
    if (os.environ.get('GITHUB_ACTIONS') != 'true' or not os.environ.get('GITHUB_RUN_ID')
            or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted'):
        raise RuntimeError('GitHub cloud execution required')
    if os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        raise RuntimeError('local machine is forbidden')

def prepare(out):
    cloud(); lock = verify_source(); out.mkdir(parents=True, exist_ok=True)
    source = ROOT / lock['source']['vendored_archive']
    checked_archive(source, lock['source']['sha256'], out / 'source')
    package = out / 'official-driver.zip'
    fetch(lock['package']['url'], package, lock['package']['sha256'])
    audit = verify_package(package, lock)
    checked_archive(package, lock['package']['sha256'], out / 'official-driver')
    (out / 'package-static.json').write_text(json.dumps(audit, indent=2) + '\n', encoding='utf8')
    shutil.copyfile(source, out / source.name)
    shutil.copytree(ROOT / 'licenses', out / 'licenses')
    shutil.copyfile(ROOT / 'LICENSE', out / 'licenses/Oreach-AGPL-3.0.txt')
    shutil.copyfile(ROOT / 'source-manifest.json', out / 'source-manifest.json')
    shutil.copyfile(ROOT / 'upstream/files.sha256.json', out / 'source-files.sha256.json')
    # 本次 helper、CI与接口文档也是对应源码资产的一部分。
    with zipfile.ZipFile(out / 'oreach-virtual-display-source.zip', 'w', zipfile.ZIP_DEFLATED) as z:
        for p in sorted(ROOT.rglob('*')):
            if p.is_file() and '__pycache__' not in p.parts:
                z.write(p, 'virtual-display/' + p.relative_to(ROOT).as_posix())
        workflow = ROOT.parent / '.github/workflows/virtual-display-control2.yml'
        z.write(workflow, '.github/workflows/virtual-display-control2.yml')
    shutil.copyfile(ROOT / 'audit/source-sbom.spdx.json', out / 'source-sbom.spdx.json')
    metadata = {'run_id': os.environ['GITHUB_RUN_ID'], 'attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
                'sha': os.environ.get('GITHUB_SHA'), 'source_hash': lock['source']['sha256']}
    (out / 'run.json').write_text(json.dumps(metadata, indent=2) + '\n', encoding='utf8')

if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--static', action='store_true')
    parser.add_argument('--package', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    lock = verify_source()
    if args.static:
        print(json.dumps({'source_integrity': 'passed', 'package': verify_package(args.package, lock) if args.package else 'not_checked'}))
    else:
        if args.output is None: parser.error('--output required')
        prepare(args.output.resolve())
