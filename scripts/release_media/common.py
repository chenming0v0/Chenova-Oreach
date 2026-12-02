# SPDX-License-Identifier: AGPL-3.0-only
"""发布文件的来源、路径和实体校验；不加载任何应用库。"""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import sys
import zipfile

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / 'scripts/media'))
from archive_io import safe_path, sha256, zip_tree


def read(path):
    return json.loads(Path(path).read_text(encoding='utf-8-sig'))


def dump(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


def require_cloud():
    if (os.environ.get('GITHUB_ACTIONS') != 'true'
            or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted'
            or os.environ.get('COMPUTERNAME', os.environ.get('HOSTNAME', '')).lower() == 'hei1491'):
        raise ValueError('发布构建与应用检查只允许真正 GitHub hosted 云端')


def identity(run_id=None, attempt=None):
    return dict(repository=os.environ['GITHUB_REPOSITORY'], source_sha=os.environ['GITHUB_SHA'],
                run_id=str(run_id or os.environ['GITHUB_RUN_ID']),
                run_attempt=str(attempt or os.environ['GITHUB_RUN_ATTEMPT']),
                lock_sha256=sha256(REPO / 'third_party/media/upstreams.lock.json'))


def preview():
    # 仅由工作流的preview输入设置；预览包不是候选，promote拒收。
    return os.environ.get('OREACH_RELEASE_PREVIEW') == '1'


def release_status():
    return 'preview' if preview() else 'candidate'


def producer_identity(record, run_id=None, attempt=None):
    expected = identity(run_id or record['run_id'], attempt or record['run_attempt'])
    if preview():
        # producer.py已核对该SHA是当前源码的祖先且原生输入未变。
        expected['source_sha'] = record['source_sha']
    return expected


def match_identity(info, expected):
    for key, value in expected.items():
        if str(info.get(key)) != str(value):
            raise ValueError('产物来源不匹配：' + key)


def file_map(root, exclude=()):
    result = {}
    folded = set()
    for path in sorted(Path(root).rglob('*')):
        if path.is_symlink():
            raise ValueError('发布实体禁止链接：' + str(path))
        if not path.is_file():
            continue
        name = path.relative_to(root).as_posix()
        safe_path(name)
        if name.casefold() in folded:
            raise ValueError('发布实体大小写冲突：' + name)
        folded.add(name.casefold())
        if name not in exclude:
            result[name] = sha256(path)
    return result


def seal(root):
    values = file_map(root, ('SHA256SUMS',))
    (Path(root) / 'SHA256SUMS').write_text(''.join(f'{digest}  {name}\n' for name, digest in values.items()), encoding='utf-8')


def verify_tree(root, legacy=False):
    expected, folded = {}, set()
    for line in (Path(root) / 'SHA256SUMS').read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ', 1)
        safe_path(name)
        if name.casefold() in folded or not re.fullmatch('[a-f0-9]{64}', digest):
            raise ValueError('校验和条目损坏或重复')
        expected[name] = digest
        folded.add(name.casefold())
    actual = file_map(root, ('SHA256SUMS',))
    # 既有原生producer的封存器排除各层SHA256SUMS；逐层再验证。
    if legacy:
        actual = {name: digest for name, digest in actual.items() if Path(name).name != 'SHA256SUMS'}
    if not expected or expected != actual:
        raise ValueError('文件集合或SHA256不符：' + str(root))
    return actual


def unzip(archive, destination):
    destination = Path(destination)
    with zipfile.ZipFile(archive) as source:
        seen = set()
        for entry in source.infolist():
            safe_path(entry.orig_filename)
            if entry.orig_filename != entry.filename:
                raise ValueError('归档名称被平台自动改写')
            if entry.filename.casefold() in seen or stat.S_ISLNK(entry.external_attr >> 16):
                raise ValueError('归档存在重名或符号链接')
            seen.add(entry.filename.casefold())
        destination.mkdir(parents=True, exist_ok=False)
        for entry in source.infolist():
            target = destination / entry.filename
            if entry.is_dir():
                target.mkdir(parents=True, exist_ok=True)
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                with source.open(entry) as src, target.open('xb') as out:
                    shutil.copyfileobj(src, out)


def nonempty(path):
    path = Path(path)
    if not path.is_file() or not path.stat().st_size:
        raise ValueError('缺少非空发布实体：' + str(path))
    return path


def copy_unique(source, destination):
    nonempty(source)
    destination = Path(destination)
    if destination.exists() and sha256(source) != sha256(destination):
        raise ValueError('同名运行库冲突：' + str(destination))
    destination.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(source, destination)


# ZIP 时间戳最早只能记录 1980-01-01；上游归档/注册表常带 1970 纪元 mtime。
ZIP_EPOCH = 315532800


def normalize_zip_mtimes(root):
    """归档前把早于 1980 的 mtime 钳到 ZIP 可表示的最早时间。"""
    for path in Path(root).rglob('*'):
        if path.is_file() and path.stat().st_mtime < ZIP_EPOCH:
            os.utime(path, (ZIP_EPOCH, ZIP_EPOCH))
    return Path(root)


def bindings(path, platform):
    text = '\n'.join(p.read_text(encoding='utf-8') for p in Path(path).rglob('*.kt'))
    common = ['request', 'platformToken', 'shutdownMedia', 'configurePlatformTailscale']
    methods = (['configurePlatformWindows', 'mediaRouteTakeover', 'mediaStartAuthorized',
                'mediaAuthorizationStatus', 'mediaAuthorizationCancel', 'mediaAuthorizationRelease']
               if platform == 'windows' else ['configurePlatformAndroid', 'androidMediaTakeRoute',
               'androidMediaStatus', 'androidMediaStart', 'androidMediaInterrupt',
               'androidMediaRelease', 'androidMediaIsAuthorized'])
    if 'package io.github.chenming0v0.oreach.ffi' not in text:
        raise ValueError('UniFFI包名错误')
    for method in common + methods:
        if not re.search(r'fun\s+`?' + method + r'`?\s*\(', text):
            raise ValueError('同库生成的UniFFI缺少正式方法：' + method)
