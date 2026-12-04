# SPDX-License-Identifier: AGPL-3.0-only
"""私有流重启能力独立核验；冻结的 CLIENT v1 集合保持原样。"""
import ctypes
import hashlib
import os
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'scripts/release_media'))
from native_contract import CLIENT

CLIENT_STREAM_V2 = {'oreach_media_client_revalidate_pairing_v2'}


def require_hosted():
    if (os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true'
            or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted'
            or os.environ.get('RUNNER_OS') != 'Windows'
            or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491'):
        raise RuntimeError('只允许真正 GitHub-hosted Windows 执行动态库/媒体测试')


def check_symbols(exports, *, legacy=False):
    if len(CLIENT) != 11 or CLIENT & CLIENT_STREAM_V2:
        raise ValueError('冻结 v1 与私有 v2 集合必须独立')
    if missing := CLIENT - set(exports):
        raise ValueError('缺少冻结 v1 导出：' + ', '.join(sorted(missing)))
    private = set(exports) & CLIENT_STREAM_V2
    if private != (set() if legacy else CLIENT_STREAM_V2):
        raise ValueError('私有流重启导出与目标能力不符')
    return {'v1': sorted(CLIENT), 'private_stream_v2': sorted(private)}


def check_library(path, *, legacy=False):
    require_hosted()
    path = Path(path).resolve(strict=True)
    with os.add_dll_directory(str(path.parent)):
        library = ctypes.CDLL(str(path))
        exports = {name for name in CLIENT | CLIENT_STREAM_V2 if hasattr(library, name)}
    return {**check_symbols(exports, legacy=legacy), 'path': str(path),
            'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}
