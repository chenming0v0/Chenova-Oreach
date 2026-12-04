# SPDX-License-Identifier: AGPL-3.0-only
"""按源码角色和媒体来源锁检查随源码资产分发的 SPDX 标记。"""
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import sys

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
from source_lock import GPL_PATCH_BINDINGS, PATCH_LICENSE
from vendor_sources import (
    ANDROID_GPL_FILES, ANDROID_GPL_LICENSE, ANDROID_OPTIONAL_GPL_FILES,
    WINDOWS_GPL_PREFIXES, VendorSourceError, is_windows_compat_header, verify_vendor_sources,
)

SOURCE_ROOTS = (
    'engine',
    'scripts/media',
    'tests/media/build',
    'tests/media/protocol',
    'tests/media/windows-client',
    'tests/media/windows-host',
    'tests/media/android-client',
    'tests/media/android-host',
    'app/src',
    'androidApp/src',
    'desktopApp/src',
    'contracts',
    'gradle',
)
SOURCE_FILES = (
    'settings.gradle.kts',
    'build.gradle.kts',
    'desktopApp/build.gradle.kts',
    'androidApp/build.gradle.kts',
    'app/build.gradle.kts',
)
CODE_SUFFIXES = frozenset({
    '.rs', '.c', '.cc', '.cpp', '.cxx', '.h', '.hh', '.hpp', '.hxx',
    '.java', '.kt', '.kts', '.go', '.py',
})
SKIP_PARTS = frozenset({'.git', 'target', 'build', '__pycache__', '.gradle', 'node_modules', 'out'})
SPDX_LINE = re.compile(
    r'^\s*(?:(?://|#|/\*|\*|<!--|--)\s*)?'
    r'SPDX-License-Identifier:\s*(.*?)\s*(?:\*/|-->)?\s*$'
)
REVISION = re.compile(r'^[0-9a-f]{40}$')
SHA256 = re.compile(r'^[0-9a-f]{64}$')
# 窗口输入与渲染 smoke fixture 随 GPL 原生 Windows 客户端一同分发。
WINDOWS_GPL_TEST_FILES = frozenset({
    'tests/media/windows-client/input_roundtrip.cpp',
    'tests/media/windows-client/renderer_smoke.cpp',
    'tests/media/windows-client/test_window.cpp',
    'tests/media/windows-client/test_window.h',
    'tests/media/windows-client/reorder/bridge_regression.cpp',
    'tests/media/windows-client/reorder/cloud_main.cpp',
    'tests/media/windows-client/reorder/event_log.h',
    'tests/media/windows-client/reorder/fixture.cpp',
    'tests/media/windows-client/reorder/fixture.h',
    'tests/media/windows-client/reorder/sink_regression.cpp',
    'tests/media/windows-client/mode_probe/cloud_main.cpp',
    'tests/media/windows-client/stream_observation.cpp',
})
PATCH_ROOT = 'third_party/media/patches'


class LicenseCheckError(ValueError):
    """诊断包含相对路径和问题摘要，不回显许可字段或源码正文。"""


def _fail(errors, path, reason):
    errors.append(f'{path}: {reason}')


def _safe_relative(value):
    if not isinstance(value, str) or not value or '\\' in value or ':' in value:
        raise ValueError('路径格式无效')
    candidate = PurePosixPath(value)
    if candidate.is_absolute() or any(part in {'', '.', '..'} for part in candidate.parts):
        raise ValueError('路径格式无效')
    return candidate.as_posix()


def _read_json(path, display, errors):
    try:
        return json.loads(path.read_text(encoding='utf-8'))
    except (OSError, UnicodeError, json.JSONDecodeError):
        _fail(errors, display, 'JSON 无法读取')
        return None


def _first_spdx(path):
    matches = []
    try:
        with path.open(encoding='utf-8', errors='replace') as source:
            for line_number, line in enumerate(source, start=1):
                if line_number > 8:
                    break
                match = SPDX_LINE.match(line.rstrip('\r\n'))
                if match:
                    matches.append(match.group(1).strip())
    except OSError:
        return None, '文件无法读取'
    if len(matches) != 1:
        return None, '缺少唯一的 SPDX 标记'
    return matches[0], None


def _load_roles(root, packages, errors):
    windows_metadata_path = root / 'engine/client/windows/sources.json'
    windows_metadata = _read_json(windows_metadata_path, 'engine/client/windows/sources.json', errors)
    windows_license = None
    if isinstance(windows_metadata, dict):
        upstream = windows_metadata.get('upstream')
        if (not isinstance(upstream, dict)
                or upstream.get('license') != 'GPL-3.0-only'
                or not isinstance(upstream.get('repository'), str)
                or not REVISION.fullmatch(str(upstream.get('revision', '')))
                or not isinstance(upstream.get('source_sha256'), dict)
                or not upstream['source_sha256']):
            _fail(errors, 'engine/client/windows/sources.json', 'Moonlight 原生目录来源角色无效')
        else:
            windows_license = upstream['license']
            doc_path = root / 'engine/client/windows/SOURCES.md'
            try:
                doc = doc_path.read_text(encoding='utf-8')
            except (OSError, UnicodeError):
                _fail(errors, 'engine/client/windows/SOURCES.md', '来源说明无法读取')
            else:
                if windows_license not in doc:
                    _fail(errors, 'engine/client/windows/SOURCES.md', '来源许可与机器可读记录不一致')

    android_doc_path = root / 'engine/client/android/SOURCES.md'
    try:
        android_doc = android_doc_path.read_text(encoding='utf-8')
    except (OSError, UnicodeError):
        android_doc = ''
        _fail(errors, 'engine/client/android/SOURCES.md', '来源说明无法读取')
    if ANDROID_GPL_LICENSE not in android_doc and 'GPL-3.0' not in android_doc:
        _fail(errors, 'engine/client/android/SOURCES.md', 'Moonlight Android GPL 来源声明缺失')
    for relative in sorted(ANDROID_GPL_FILES):
        if Path(relative).name not in android_doc:
            _fail(errors, 'engine/client/android/SOURCES.md', f'缺少文件角色说明：{relative}')

    sunshine = packages.get('sunshine')
    if not isinstance(sunshine, dict) or not isinstance(sunshine.get('license'), str):
        _fail(errors, 'third_party/media/upstreams.lock.json', 'Sunshine 固定来源许可缺失')
        sunshine_license = None
    else:
        sunshine_license = sunshine['license']
    return windows_license, sunshine_license


def _load_lock(root, lock_path, errors):
    lock_display = lock_path.relative_to(root).as_posix()
    lock = _read_json(lock_path, lock_display, errors)
    if not isinstance(lock, dict) or lock.get('schema') != 1:
        _fail(errors, lock_display, '来源锁 schema 不受支持')
        return None, {}, {}, set()

    packages = {}
    for package in lock.get('packages', []):
        if not isinstance(package, dict):
            _fail(errors, lock_display, '来源锁 package 记录无效')
            continue
        package_id = package.get('id')
        license_expression = package.get('license')
        revision = package.get('revision')
        source_subdir = package.get('source_subdir')
        if (not isinstance(package_id, str) or not package_id
                or package_id in packages
                or not isinstance(license_expression, str) or not license_expression
                or license_expression == 'NOASSERTION'
                or not isinstance(revision, str) or not REVISION.fullmatch(revision)
                or not isinstance(source_subdir, str)):
            _fail(errors, lock_display, '来源锁 package 身份或许可记录无效')
            continue
        try:
            _safe_relative(source_subdir)
        except ValueError:
            _fail(errors, lock_display, '来源锁 package 目录无效')
            continue
        packages[package_id] = package

    package_patch_roles = {}
    for package_id, package in packages.items():
        for record in package.get('patch_series', []):
            if not isinstance(record, dict):
                _fail(errors, lock_display, f'{package_id} 补丁记录无效')
                continue
            try:
                relative = _safe_relative(record.get('path'))
            except ValueError:
                _fail(errors, lock_display, f'{package_id} 补丁路径无效')
                continue
            if relative in package_patch_roles:
                _fail(errors, relative, '补丁在来源锁中重复绑定')
                continue
            package_patch_roles[relative] = (package_id, package['license'], record.get('sha256'))

    integration_patch_roles = {}
    for record in lock.get('integration_files', []):
        if not isinstance(record, dict):
            _fail(errors, lock_display, '集成文件记录无效')
            continue
        try:
            relative = _safe_relative(record.get('path'))
        except ValueError:
            _fail(errors, lock_display, '集成文件路径无效')
            continue
        if relative.startswith(PATCH_ROOT + '/') and relative.endswith('.patch'):
            if relative in integration_patch_roles:
                _fail(errors, relative, '补丁在来源锁中重复绑定')
                continue
            integration_patch_roles[relative] = record

    return lock, packages, package_patch_roles, set(integration_patch_roles)


def _verify_package_patches(root, roles, errors):
    for relative, (package_id, license_expression, expected_sha) in sorted(roles.items()):
        path = root / relative
        if not isinstance(expected_sha, str) or not SHA256.fullmatch(expected_sha):
            _fail(errors, relative, '来源锁补丁摘要无效')
            continue
        try:
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
        except OSError:
            _fail(errors, relative, f'锁定补丁缺失（来源 {package_id}，许可 {license_expression}）')
            continue
        if digest != expected_sha:
            _fail(errors, relative, f'补丁摘要与来源锁不符（许可 {license_expression}）')


def _check_integration_patch(root, lock, packages, relative, record, errors):
    component_id = record.get('component')
    component = packages.get(component_id)
    license_expression = record.get('license')
    expected_sha = record.get('sha256')
    target = record.get('target')
    if not isinstance(component, dict):
        _fail(errors, relative, '补丁组件未在来源锁中登记')
        return
    if (not isinstance(license_expression, str) or not license_expression
            or record.get('source_license') != component.get('license')
            or record.get('source_revision') != component.get('revision')):
        _fail(errors, relative, '补丁许可或来源 revision 与固定组件不一致')
    try:
        target = _safe_relative(target)
    except ValueError:
        _fail(errors, relative, '锁定补丁目标路径无效')
        target = None
    binding = GPL_PATCH_BINDINGS.get(relative)
    if binding and (component_id != binding['component']
                    or target != binding['target']
                    or license_expression != PATCH_LICENSE):
        _fail(errors, relative, 'GPL 来源补丁角色与固定绑定不一致')
    source_target = f'sources/{component["source_subdir"]}'
    prepared_target = lock.get('android_host', {}).get('sunshine_base')
    if target != source_target and not (
            component_id == 'sunshine' and isinstance(prepared_target, str)
            and target == prepared_target):
        _fail(errors, relative, '锁定补丁目标与组件来源树不一致')
    if not isinstance(expected_sha, str) or not SHA256.fullmatch(expected_sha):
        _fail(errors, relative, '锁定补丁 SHA-256 无效')
        return
    patch_path = root / relative
    try:
        digest = hashlib.sha256(patch_path.read_bytes()).hexdigest()
    except OSError:
        _fail(errors, relative, '来源锁目标补丁不存在')
        return
    if digest != expected_sha:
        _fail(errors, relative, '补丁摘要与来源锁不符')
    actual, problem = _first_spdx(patch_path)
    if problem:
        _fail(errors, relative, problem)
    elif actual != license_expression:
        _fail(errors, relative, 'SPDX 与来源许可不匹配')


def _expected_code_license(relative, windows_license, sunshine_license):
    if (relative.startswith(WINDOWS_GPL_PREFIXES)
            or relative in WINDOWS_GPL_TEST_FILES):
        return windows_license
    if relative in ANDROID_GPL_FILES | ANDROID_OPTIONAL_GPL_FILES:
        return ANDROID_GPL_LICENSE
    if relative == 'engine/host/android/native/audio_android.cpp':
        return sunshine_license
    return 'AGPL-3.0-only'


def _scan_code(root, windows_license, sunshine_license, errors, vendor_files):
    checked = 0
    for source_root in SOURCE_ROOTS:
        directory = root / source_root
        if not directory.is_dir():
            _fail(errors, source_root, '源码归档目录缺失')
            continue
        for path in sorted(directory.rglob('*')):
            relative = path.relative_to(root).as_posix()
            if (not path.is_file() or path.is_symlink()
                    or (path.suffix.lower() not in CODE_SUFFIXES
                        and not is_windows_compat_header(relative))):
                continue
            # 按源码根内的路径过滤生成目录，避免将源码根自身的 build 名称误判为产物。
            source_relative = PurePosixPath(path.relative_to(directory).as_posix())
            if SKIP_PARTS.intersection(source_relative.parts):
                continue
            checked += 1
            if relative in vendor_files:
                continue
            expected = _expected_code_license(relative, windows_license, sunshine_license)
            actual, problem = _first_spdx(path)
            if expected is None:
                _fail(errors, relative, '来源许可角色无法确定')
            elif problem:
                _fail(errors, relative, problem)
            elif actual != expected:
                _fail(errors, relative, 'SPDX 与来源许可不匹配')

    for relative in SOURCE_FILES:
        path = root / relative
        if not path.is_file():
            _fail(errors, relative, '源码归档 Kotlin 构建脚本缺失')
            continue
        if path.suffix.lower() not in CODE_SUFFIXES:
            continue
        checked += 1
        actual, problem = _first_spdx(path)
        if problem:
            _fail(errors, relative, problem)
        elif actual != 'AGPL-3.0-only':
            _fail(errors, relative, 'SPDX 与来源许可不匹配')

    windows_native = root / 'engine/client/windows/native'
    if windows_native.is_dir() and not any(
            path.is_file() and path.suffix.lower() in CODE_SUFFIXES
            for path in windows_native.rglob('*')):
        _fail(errors, 'engine/client/windows/native', '锁定的 Moonlight 原生源码目录为空')
    for relative in sorted(ANDROID_GPL_FILES):
        if not (root / relative).is_file():
            _fail(errors, relative, '来源说明锁定的 GPL 文件缺失')
    return checked


def scan_repository(root=REPO):
    """扫描将随媒体源码资产分发的代码和锁定补丁。"""
    root = Path(root).resolve()
    errors = []
    lock_path = root / 'third_party/media/upstreams.lock.json'
    lock, packages, package_patch_roles, integration_patch_paths = _load_lock(root, lock_path, errors)
    if lock is None:
        raise LicenseCheckError('\n'.join(errors))

    windows_license, sunshine_license = _load_roles(root, packages, errors)
    _verify_package_patches(root, package_patch_roles, errors)

    patch_directory = root / PATCH_ROOT
    actual_patch_paths = {
        path.relative_to(root).as_posix()
        for path in patch_directory.rglob('*.patch')
        if path.is_file() and not path.is_symlink()
    } if patch_directory.is_dir() else set()
    if actual_patch_paths != integration_patch_paths:
        for relative in sorted(actual_patch_paths - integration_patch_paths):
            _fail(errors, relative, '补丁目标未绑定来源锁')
        for relative in sorted(integration_patch_paths - actual_patch_paths):
            _fail(errors, relative, '来源锁补丁目标不存在')
    integration_records = {
        record['path']: record
        for record in lock.get('integration_files', [])
        if isinstance(record, dict) and isinstance(record.get('path'), str)
        and record['path'].startswith(PATCH_ROOT + '/') and record['path'].endswith('.patch')
    }
    for relative in sorted(integration_patch_paths & actual_patch_paths):
        _check_integration_patch(root, lock, packages, relative, integration_records[relative], errors)

    try:
        vendor = verify_vendor_sources(root)
    except VendorSourceError as error:
        errors.append(str(error))
        vendor = {'files': {}}
    checked_files = _scan_code(root, windows_license, sunshine_license, errors, vendor['files'])
    if errors:
        raise LicenseCheckError('\n'.join(sorted(set(errors))))
    return {'code_files': checked_files, 'locked_integration_patches': len(integration_patch_paths),
            'locked_package_patches': len(package_patch_roles)}


def main():
    root = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else REPO
    if len(sys.argv) > 2:
        raise SystemExit('用法：python -B check_spdx_coverage.py [仓库根目录]')
    try:
        report = scan_repository(root)
    except LicenseCheckError as error:
        print('SPDX 检查失败：')
        for item in str(error).splitlines():
            print(f'- {item}')
        return 1
    print('SPDX 检查通过：'
          f'{report["code_files"]} 个代码文件，'
          f'{report["locked_integration_patches"]} 个来源锁集成补丁，'
          f'{report["locked_package_patches"]} 个来源包补丁。')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
