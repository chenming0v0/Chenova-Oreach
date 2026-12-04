# SPDX-License-Identifier: AGPL-3.0-only
"""按固定来源角色核验媒体源码和补丁的 SPDX 标记。"""
import argparse
import json
import re
import subprocess
import sys
from pathlib import Path, PurePosixPath

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'scripts/media'))
from vendor_sources import (
    ANDROID_GPL_FILES, ANDROID_GPL_LICENSE, ANDROID_OPTIONAL_GPL_FILES,
    WINDOWS_GPL_PREFIXES, VendorSourceError, is_windows_compat_header, verify_vendor_sources,
)
LOCK_PATH = Path('third_party/media/upstreams.lock.json')
AGPL = 'AGPL-3.0-only'
SOURCE_EXTENSIONS = {
    '.rs', '.c', '.cc', '.cpp', '.cxx', '.h', '.hh', '.hpp', '.hxx',
    '.java', '.kt', '.kts', '.go', '.py',
}
PATCH_ROOTS = (
    'engine/host/windows/upstream/',
    'scripts/media/patches/',
    'third_party/media/patches/',
)
SKIP_DIRECTORY_NAMES = {
    '.git', '.gradle', 'build', 'cache', 'dist', 'node_modules',
    'output', 'target',
}
SPDX_MARKER = 'SPDX-License-Identifier:'


class LicenseScanError(ValueError):
    """许可清单或源码标记与固定来源角色不一致。"""


def _repo_path(value, label):
    if not isinstance(value, str) or not value:
        raise LicenseScanError(f'{label} 路径为空或格式错误')
    if '\\' in value:
        raise LicenseScanError(f'{label} 必须使用仓库相对 POSIX 路径')
    path = PurePosixPath(value)
    if path.is_absolute() or re.match(r'^[A-Za-z]:', value) or any(part in ('', '.', '..') for part in value.split('/')):
        raise LicenseScanError(f'{label} 路径不安全：{value}')
    return path.as_posix()


def _tracked_paths(root):
    result = subprocess.run(
        ['git', 'ls-files', '-z'], cwd=root, check=True,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE,
    )
    try:
        return {item.decode('utf-8') for item in result.stdout.split(b'\0') if item}
    except UnicodeDecodeError as error:
        raise LicenseScanError('Git 跟踪路径不是 UTF-8') from error


def _packages(lock):
    records = lock.get('packages')
    if not isinstance(records, list) or not records:
        raise LicenseScanError('来源锁缺少 packages')
    packages = {}
    for record in records:
        if not isinstance(record, dict):
            raise LicenseScanError('来源锁 package 记录格式错误')
        package_id = record.get('id')
        license_expression = record.get('license')
        if not isinstance(package_id, str) or not package_id or package_id in packages:
            raise LicenseScanError('来源锁 package id 缺失或重复')
        if not isinstance(license_expression, str) or not license_expression.strip():
            raise LicenseScanError(f'来源锁缺少许可证表达式：{package_id}')
        packages[package_id] = record
    return packages


def _patch_roles(lock, packages):
    roles = {}

    def add(path_value, license_expression, label):
        path = _repo_path(path_value, label)
        if not path.endswith('.patch') or not path.startswith(PATCH_ROOTS):
            raise LicenseScanError(f'{label} 不在受检补丁目录：{path}')
        if not isinstance(license_expression, str) or not license_expression.strip():
            raise LicenseScanError(f'{label} 缺少 SPDX 许可证表达式：{path}')
        previous = roles.get(path)
        if previous is not None and previous != license_expression:
            raise LicenseScanError(f'来源锁对同一补丁声明了冲突许可证：{path}')
        roles[path] = license_expression

    for package in packages.values():
        series = package.get('patch_series', [])
        if not isinstance(series, list):
            raise LicenseScanError(f'来源锁 patch_series 格式错误：{package["id"]}')
        for patch in series:
            if not isinstance(patch, dict):
                raise LicenseScanError(f'来源锁 patch_series 记录格式错误：{package["id"]}')
            add(patch.get('path'), package['license'], f'package {package["id"]}')

    integration_files = lock.get('integration_files', [])
    if not isinstance(integration_files, list):
        raise LicenseScanError('来源锁 integration_files 格式错误')
    for item in integration_files:
        if not isinstance(item, dict):
            raise LicenseScanError('来源锁 integration_files 记录格式错误')
        path = item.get('path')
        if not isinstance(path, str) or not path.endswith('.patch'):
            continue
        component = item.get('component')
        if component is not None and component not in packages:
            raise LicenseScanError(f'补丁引用了未锁定组件：{path}')
        source_license = item.get('source_license')
        if source_license is not None and component is not None:
            if source_license != packages[component]['license']:
                raise LicenseScanError(f'补丁上游许可证与组件来源锁不一致：{path}')
        license_expression = item.get('license')
        normalized = _repo_path(path, 'integration_files')
        if license_expression is None:
            license_expression = roles.get(normalized)
        add(normalized, license_expression, 'integration_files')
    return roles


def _skip(path):
    return any(part.casefold() in SKIP_DIRECTORY_NAMES for part in PurePosixPath(path).parts)


def _source_targets(tracked_paths):
    return {
        path for path in tracked_paths
        if path.startswith('engine/')
        and (PurePosixPath(path).suffix.casefold() in SOURCE_EXTENSIONS
             or is_windows_compat_header(path))
        and not _skip(path)
    }


def _android_gpl_roles(root, tracked_paths):
    doc_path = 'engine/client/android/SOURCES.md'
    doc = root / doc_path
    if doc_path not in tracked_paths or not doc.is_file():
        raise LicenseScanError('Android 直接衍生源码缺少 SOURCES.md')
    text = doc.read_text(encoding='utf-8')
    if ANDROID_GPL_LICENSE not in text and 'GPL-3.0' not in text:
        raise LicenseScanError('Android SOURCES.md 未声明 GPL 来源')
    for path in sorted(ANDROID_GPL_FILES):
        if path not in tracked_paths or not (root / path).is_file():
            raise LicenseScanError(f'Android 音频 GPL 文件缺失：{path}')
        if PurePosixPath(path).name not in text:
            raise LicenseScanError(f'Android SOURCES.md 未说明音频角色：{path}')
    return {path: ANDROID_GPL_LICENSE
            for path in ANDROID_GPL_FILES | ANDROID_OPTIONAL_GPL_FILES
            if path in tracked_paths}


def _source_roles(root, lock, packages, tracked_paths, source_paths):
    roles = {}
    windows_paths = [path for path in source_paths if path.startswith(WINDOWS_GPL_PREFIXES)]
    if windows_paths:
        manifest_path = 'engine/client/windows/sources.json'
        if manifest_path not in tracked_paths:
            raise LicenseScanError('Windows Moonlight 来源缺少 sources.json')
        manifest = json.loads((root / manifest_path).read_text(encoding='utf-8'))
        license_expression = manifest.get('upstream', {}).get('license')
        if not isinstance(license_expression, str) or not license_expression.strip():
            raise LicenseScanError('Windows Moonlight 来源没有许可证表达式')
        for path in windows_paths:
            roles[path] = license_expression

    android_roles = _android_gpl_roles(root, tracked_paths)
    for path, license_expression in android_roles.items():
        if path in source_paths:
            roles[path] = license_expression

    host_audio_path = 'engine/host/android/native/audio_android.cpp'
    if host_audio_path in source_paths:
        host_record = lock.get('android_host')
        manifest_path = host_record.get('core_sources') if isinstance(host_record, dict) else None
        manifest_path = _repo_path(manifest_path, 'android_host.core_sources')
        if manifest_path not in tracked_paths:
            raise LicenseScanError('Android Sunshine 来源清单不存在')
        manifest_text = (root / manifest_path).read_text(encoding='utf-8')
        if 'native/audio_android.cpp' not in manifest_text:
            raise LicenseScanError('Android Sunshine 来源清单未包含 audio_android.cpp')
        sunshine = packages.get('sunshine')
        if sunshine is None:
            raise LicenseScanError('来源锁缺少 Sunshine 组件')
        roles[host_audio_path] = sunshine['license']

    return roles


def _spdx(path, root):
    text = (root / path).read_text(encoding='utf-8')
    lines = text.splitlines()[:8]
    if path.endswith('.patch'):
        before_diff = []
        for line in lines:
            if line.startswith(('--- ', 'diff --git ')):
                break
            before_diff.append(line)
        lines = before_diff
    suffix = PurePosixPath(path).suffix.casefold()
    if suffix in {'.py', '.patch'}:
        pattern = re.compile(r'^\s*#\s*SPDX-License-Identifier:\s*(.*?)\s*$')
    else:
        pattern = re.compile(r'^\s*(?://|/\*|\*)\s*SPDX-License-Identifier:\s*(.*?)\s*(?:\*/)?\s*$')
    found = []
    malformed = False
    for line in lines:
        if SPDX_MARKER not in line:
            continue
        match = pattern.match(line)
        if match:
            expression = match.group(1).strip()
            if expression:
                found.append(expression)
            else:
                malformed = True
        else:
            malformed = True
    if malformed or len(found) != 1:
        raise LicenseScanError(f'{path}: 前 8 行必须且只能有一个有效 SPDX 标记')
    return found[0]


def scan_source_tree(root=ROOT, lock_path=None, tracked_paths=None):
    root = Path(root).resolve()
    lock_path = Path(lock_path) if lock_path is not None else root / LOCK_PATH
    if not lock_path.is_absolute():
        lock_path = root / lock_path
    try:
        lock = json.loads(lock_path.read_text(encoding='utf-8'))
    except (OSError, json.JSONDecodeError) as error:
        raise LicenseScanError(f'无法读取来源锁 JSON：{error.__class__.__name__}') from error
    if not isinstance(lock, dict):
        raise LicenseScanError('来源锁根节点必须是 JSON object')

    packages = _packages(lock)
    tracked_paths = set(tracked_paths) if tracked_paths is not None else _tracked_paths(root)
    source_paths = _source_targets(tracked_paths)
    if not source_paths:
        raise LicenseScanError('没有找到受检 engine 源码')

    patch_roles = _patch_roles(lock, packages)
    actual_patch_paths = {
        path for path in tracked_paths
        if path.startswith(PATCH_ROOTS)
        and path.endswith('.patch')
        and not _skip(path)
    }
    if actual_patch_paths != set(patch_roles):
        missing = sorted(set(patch_roles) - actual_patch_paths)
        unlisted = sorted(actual_patch_paths - set(patch_roles))
        details = []
        if missing:
            details.append('来源锁目标缺失或路径已变化：' + ', '.join(missing))
        if unlisted:
            details.append('存在未由来源锁约束的补丁：' + ', '.join(unlisted))
        raise LicenseScanError('; '.join(details))

    try:
        vendor = verify_vendor_sources(root, tracked_paths)
    except VendorSourceError as error:
        raise LicenseScanError(str(error)) from error
    source_roles = _source_roles(root, lock, packages, tracked_paths, source_paths)
    errors = []
    for path in sorted(source_paths):
        if path in vendor['files']:
            continue
        if not (root / path).is_file():
            errors.append(f'{path}: Git 目录项不存在')
            continue
        expected = source_roles.get(path, AGPL)
        try:
            actual = _spdx(path, root)
        except (OSError, UnicodeDecodeError, LicenseScanError) as error:
            errors.append(str(error))
            continue
        if actual != expected:
            errors.append(f'{path}: SPDX 为 {actual}，来源角色要求 {expected}')
    for path, expected in sorted(patch_roles.items()):
        if not (root / path).is_file():
            errors.append(f'{path}: 来源锁补丁目标不存在')
            continue
        try:
            actual = _spdx(path, root)
        except (OSError, UnicodeDecodeError, LicenseScanError) as error:
            errors.append(str(error))
            continue
        if actual != expected:
            errors.append(f'{path}: SPDX 为 {actual}，来源锁要求 {expected}')
    if errors:
        raise LicenseScanError('\n'.join(errors))
    return {'source_count': len(source_paths), 'patch_count': len(patch_roles)}


def main(argv=None):
    parser = argparse.ArgumentParser(description='按来源锁和路径角色核验媒体源码 SPDX')
    parser.add_argument('--root', type=Path, default=ROOT, help='Oreach 仓库根目录')
    parser.add_argument('--lock', type=Path, default=None, help='来源锁路径；默认使用仓库固定锁')
    args = parser.parse_args(argv)
    try:
        result = scan_source_tree(args.root, args.lock)
    except (LicenseScanError, OSError, json.JSONDecodeError) as error:
        print(f'SPDX 检查失败：{error}', file=sys.stderr)
        return 1
    print(f"SPDX 检查通过：{result['source_count']} 份多语言源码、{result['patch_count']} 份锁定补丁。")
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
