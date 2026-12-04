# SPDX-License-Identifier: AGPL-3.0-only
import datetime
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import uuid
from archive_io import sha256
from source_lock import REPO, dump


def build_info(lock, stage, source_sha=None):
    source_sha = source_sha or os.environ.get('GITHUB_SHA')
    if not source_sha:
        source_sha = subprocess.check_output(['git', '-C', str(REPO), 'rev-parse', 'HEAD'], text=True).strip()
    if not re.fullmatch('[a-f0-9]{40}', source_sha):
        raise ValueError('需要完整 Oreach source SHA')
    return {'schema': 1, 'stage': stage, 'source_sha': source_sha,
            'run_id': os.environ.get('GITHUB_RUN_ID', 'local-static'),
            'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT', '0'),
            'repository': os.environ.get('GITHUB_REPOSITORY', 'chenming0v0/Chenova-Oreach'),
            'lock_sha256': lock['_sha256'], 'python': platform.python_version(),
            'upstream_revisions': {p['id']: p['revision'] for p in lock['packages']},
            'build_script_hashes': {p.relative_to(REPO / 'scripts/media').as_posix(): sha256(p)
                                    for p in sorted((REPO / 'scripts/media').rglob('*'))
                                    if p.is_file() and '__pycache__' not in p.parts and p.suffix != '.pyc'},
            'created_utc': datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ'),
            'media_e2e': 'not-run', 'application_integration': 'pending'}


def require_cloud_windows():
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_OS') != 'Windows':
        raise RuntimeError('构建与 Windows 依赖准备只允许在 GitHub Actions Windows runner 执行')
    if os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        raise RuntimeError('禁止将本机注册为 GitHub runner 执行媒体构建')
    if os.environ.get('MSYSTEM') != 'UCRT64':
        raise RuntimeError('需要 MSYS2 UCRT64 shell')


def collect_licenses(lock, sources, output):
    result = []
    for p in lock['packages']:
        entries = []
        for relative in p['license_files']:
            src = sources / p['source_subdir'] / relative
            if not src.is_file() or not src.stat().st_size:
                raise ValueError(f'缺少许可证实体：{src}')
            dest = output / p['id'] / relative
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dest)
            entries.append({'path': dest.relative_to(output).as_posix(), 'sha256': sha256(dest)})
        result.append({'id': p['id'], 'license': p['license'], 'revision': p['revision'], 'files': entries})
    dump(output / 'index.json', result)
    return result


def spdx(lock, info, extra=()):
    packages = []
    for p in lock['packages']:
        packages.append({'SPDXID': 'SPDXRef-' + p['id'], 'name': p['id'],
                         'versionInfo': p['revision'], 'downloadLocation': p['archive_url'] or p['repository'] + '/tree/' + p['revision'],
                         'filesAnalyzed': False, 'licenseDeclared': p['license'],
                         'licenseConcluded': p['license'], 'copyrightText': 'NOASSERTION',
                         'checksums': [{'algorithm': 'SHA256', 'checksumValue': p['archive_sha256'] or p['source_manifest_sha256']}],
                         'sourceInfo': f'{p["repository"]}@{p["revision"]}; checksum covers archive or canonical file manifest as declared in upstreams.lock.json; exclusions and patches in that lock'})
    packages.extend(extra)
    return {'spdxVersion': 'SPDX-2.3', 'dataLicense': 'CC0-1.0', 'SPDXID': 'SPDXRef-DOCUMENT',
            'name': 'Oreach-media-' + info['source_sha'],
            'documentNamespace': 'https://github.com/chenming0v0/Chenova-Oreach/media-sbom/' + str(uuid.uuid4()),
            'creationInfo': {'created': info['created_utc'], 'creators': ['Tool: Oreach-media-task46']},
            'packages': packages,
            'relationships': [{'spdxElementId': 'SPDXRef-DOCUMENT', 'relationshipType': 'DESCRIBES',
                               'relatedSpdxElement': p['SPDXID']} for p in packages]}


def checksum_directory(root):
    files = sorted(p for p in root.rglob('*') if p.is_file() and p.name != 'SHA256SUMS')
    (root / 'SHA256SUMS').write_text(''.join(f'{sha256(p)}  {p.relative_to(root).as_posix()}\n' for p in files), encoding='utf-8', newline='\n')


def dependency_packages(bundle):
    """把云端实际依赖实体并入 SPDX；未审核的许可证结论保留 NOASSERTION。"""
    bundle = Path(bundle)
    result = []
    for component in ['msys2', 'npm']:
        manifest = bundle / component / 'expanded-lock.json'
        if not manifest.exists():
            continue
        data = json.loads(manifest.read_text(encoding='utf-8'))
        for index, p in enumerate(data['packages']):
            binary = p['binary'] if component == 'msys2' else {'url': p['url'], 'sha256': p['sha256']}
            declared = ' AND '.join(p['license']) if component == 'msys2' else p['license_declared']
            if declared.startswith('custom') or ':' in declared:
                declared = 'NOASSERTION'
            result.append({'SPDXID': f'SPDXRef-{component}-{index}', 'name': p['name'],
                           'versionInfo': p['version'], 'downloadLocation': binary['url'], 'filesAnalyzed': False,
                           'licenseDeclared': declared, 'licenseConcluded': 'NOASSERTION',
                           'copyrightText': 'NOASSERTION',
                           'checksums': [{'algorithm': 'SHA256', 'checksumValue': binary['sha256']}],
                           'sourceInfo': json.dumps(p.get('source', {'archive': p['archive']} if component == 'npm' else {}))})
    if not (bundle / 'ffmpeg/expanded-lock.json').exists():
        return result
    ff = json.loads((bundle / 'ffmpeg/expanded-lock.json').read_text(encoding='utf-8'))
    result.append({'SPDXID': 'SPDXRef-ffmpeg-prepared', 'name': 'Windows-AMD64-ffmpeg',
                   'downloadLocation': ff['url'], 'filesAnalyzed': False,
                   'licenseDeclared': 'GPL-2.0-or-later', 'licenseConcluded': 'NOASSERTION',
                   'copyrightText': 'NOASSERTION',
                   'checksums': [{'algorithm': 'SHA256', 'checksumValue': ff['sha256']}],
                   'sourceInfo': 'Pinned build-deps and its complete codec gitlinks are in upstreams.lock.json'})
    return result
