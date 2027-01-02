#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""递归脱敏 Android 失败证据；私钥、数据库及受污染二进制不得上传。"""
import copy
import io
import json
import os
from pathlib import Path
import re
import tarfile
import tempfile

TEXT_SUFFIXES = {'.txt', '.log', '.json', '.xml', '.yaml', '.yml', '.md', '.csv', '.tsv'}
PRIVATE_NAMES = {
    'tls-key.pem', 'tls-cert.pem', 'bootstrap-key.pem', 'bootstrap-cert.pem',
    'onexus.sqlite3', 'onexus.sqlite3-wal', 'onexus.sqlite3-shm',
    'registration-invite.txt', 'onexus-server.log', 'server-process.json',
    'runtime.env', 'handoff-file.txt',
}
TOKEN = re.compile(rb'\b[ad]1_[A-Za-z0-9_-]{43}\b')
PRIVATE_CONTENT = re.compile(rb'-----BEGIN (?:[A-Z ]+ )?PRIVATE KEY-----|SQLite format 3\x00|"password_hash"\s*:')


def ensure_temp_boundary(evidence_root, private_root, runner_temp):
    evidence, private, temporary = (Path(path).resolve() for path in (evidence_root, private_root, runner_temp))
    return (
        evidence != temporary and private != temporary
        and evidence.is_relative_to(temporary) and private.is_relative_to(temporary)
        and not evidence.is_relative_to(private) and not private.is_relative_to(evidence)
    )


def _private_name(name):
    normalized = str(name).replace('\\', '/').casefold()
    parts = [part for part in normalized.split('/') if part]
    base = parts[-1] if parts else normalized
    return base in PRIVATE_NAMES or (base == 'config.json' and 'onexus-data' in parts)


def _needles(values):
    return sorted({value.encode('utf-8') for value in values if value}, key=len, reverse=True)


def _replace(data, needles):
    for needle in needles:
        data = data.replace(needle, b'[REDACTED]')
    return TOKEN.sub(b'[REDACTED]', data)


def _replace_name(text, needles):
    return _replace(text.encode('utf-8'), needles).decode('utf-8')


def _contains(path, needles):
    overlap = max([64, *(len(needle) for needle in needles)]) - 1
    tail = b''
    with Path(path).open('rb') as stream:
        while block := stream.read(1024 * 1024):
            chunk = tail + block
            if any(needle in chunk for needle in needles) or TOKEN.search(chunk) or PRIVATE_CONTENT.search(chunk):
                return True
            tail = chunk[-overlap:] if overlap else b''
    return False


def _new_result():
    return {'redacted_files': 0, 'modified_binary_files': 0, 'removed_private_files': 0}


def _redact_tar(path, needles):
    """重写归档而不解包到文件系统；保持普通媒体成员原样。"""
    result = _new_result()
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as target:
            temporary = Path(target.name)
            with tarfile.open(path, 'r:*') as source, tarfile.open(fileobj=target, mode='w') as output:
                for member in source:
                    if member.issym() or member.islnk() or _private_name(member.name):
                        result['removed_private_files'] += 1
                        continue
                    info = copy.copy(member)
                    info.pax_headers = {
                        _replace_name(key, needles): _replace_name(value, needles)
                        for key, value in member.pax_headers.items()
                    }
                    for key in ('name', 'linkname', 'uname', 'gname'):
                        setattr(info, key, _replace_name(getattr(info, key), needles))
                    if member.isfile():
                        with source.extractfile(member) as stream:
                            data = stream.read()
                        if PRIVATE_CONTENT.search(data):
                            result['removed_private_files'] += 1
                            continue
                        redacted = _replace(data, needles)
                        if redacted != data and Path(info.name).suffix.lower() not in TEXT_SUFFIXES:
                            result['modified_binary_files'] += 1
                            continue
                        info.size = len(redacted)
                        output.addfile(info, io.BytesIO(redacted))
                        if redacted != data or info.name != member.name or info.pax_headers != member.pax_headers:
                            result['redacted_files'] += 1
                    elif member.isdir():
                        output.addfile(info)
            target.flush()
            os.fsync(target.fileno())
        os.replace(temporary, path)
        temporary = None
    except (OSError, tarfile.TarError, ValueError):
        # 损坏归档不能安全检查；保留其他证据并令门禁失败。
        path.unlink(missing_ok=True)
        result['removed_private_files'] += 1
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
    return result


def redact_tree(root, values, *, text_only=False):
    root = Path(root)
    needles = _needles(values)
    result = _new_result()
    if not root.exists():
        return result
    for path in sorted(root.rglob('*'), key=lambda item: len(item.parts), reverse=True):
        if path.is_symlink():
            path.unlink()
            result['removed_private_files'] += 1
            continue
        if not path.is_file():
            continue
        if not text_only and _private_name(path.relative_to(root).as_posix()):
            path.unlink()
            result['removed_private_files'] += 1
            continue
        suffix = path.suffix.lower()
        if suffix == '.tar' and not text_only:
            counts = _redact_tar(path, needles)
            for name, count in counts.items():
                result[name] += count
        elif suffix in TEXT_SUFFIXES:
            data = path.read_bytes()
            if not text_only and PRIVATE_CONTENT.search(data):
                path.unlink()
                result['removed_private_files'] += 1
                continue
            redacted = _replace(data, needles)
            if redacted != data:
                path.write_bytes(redacted)
                result['redacted_files'] += 1
        elif not text_only and _contains(path, needles):
            path.unlink()
            result['modified_binary_files'] += 1
            continue
        safe_name = _replace_name(path.name, needles)
        if safe_name != path.name and path.exists():
            path.rename(path.with_name(safe_name))
            result['redacted_files'] += 1
    return result


def secret_leak_count(root, values, *, text_only=False):
    root = Path(root)
    needles = _needles(values)
    leaks = 0
    if not root.exists():
        return leaks
    for path in root.rglob('*'):
        if path.is_symlink():
            leaks += 1
        elif any(value in path.relative_to(root).as_posix() for value in values if value):
            leaks += 1
        elif path.is_file() and (not text_only or path.suffix.lower() in TEXT_SUFFIXES):
            if _contains(path, needles):
                leaks += 1
    return leaks


def forbidden_private_file_count(root):
    count = 0
    root = Path(root)
    for path in root.rglob('*'):
        if path.is_symlink() or _private_name(path.relative_to(root).as_posix()):
            count += 1
        elif path.is_file() and path.suffix.lower() == '.tar':
            try:
                with tarfile.open(path, 'r:*') as archive:
                    count += sum(_private_name(member.name) or member.issym() or member.islnk() for member in archive)
            except (OSError, tarfile.TarError):
                count += 1
    return count


def refresh_size_manifests(root):
    root = Path(root)
    directories = {path.parent for name in ('SHA256SUMS', 'FILE_SIZES.json')
                   for path in root.rglob(name)}
    for directory in sorted(directories):
        # 脱敏后仅刷新临时产物大小清单，不保留失效的旧摘要清单。
        (directory / 'SHA256SUMS').unlink(missing_ok=True)
        manifest = directory / 'FILE_SIZES.json'
        files = [{'path': path.name, 'bytes': path.stat().st_size}
                 for path in sorted(directory.iterdir())
                 if path.is_file() and path != manifest and not path.is_symlink()]
        manifest.write_text(json.dumps(files, indent=2) + '\n', encoding='utf-8')


def audit_artifacts(evidence_root, private_root, runner_temp, values):
    evidence = Path(evidence_root)
    boundary_ok = ensure_temp_boundary(evidence_root, private_root, runner_temp)
    if not boundary_ok:
        raise ValueError('artifact and private paths must be disjoint runner-temp children')
    redaction = redact_tree(evidence, values)
    refresh_size_manifests(evidence)
    leaks = secret_leak_count(evidence, values)
    forbidden = forbidden_private_file_count(evidence)
    safe = leaks == 0 and forbidden == 0
    passed = safe and not redaction['modified_binary_files'] and not redaction['removed_private_files']
    result = {
        'schema_version': 1, 'status': 'passed' if passed else 'failed', 'upload_safe': safe,
        'evidence_and_private_paths_disjoint_under_runner_temp': boundary_ok,
        'redacted_file_count': redaction['redacted_files'],
        'removed_binary_file_count': redaction['modified_binary_files'],
        'removed_private_file_count': redaction['removed_private_files'],
        'residual_secret_file_count': leaks, 'forbidden_private_file_count': forbidden,
    }
    evidence.mkdir(parents=True, exist_ok=True)
    (evidence / 'artifact-secret-audit.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    return result
