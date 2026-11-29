# SPDX-License-Identifier: AGPL-3.0-only
"""绑定调用方的 MSYS2 工具，避免 Windows System32 的 WSL bash 抢占。"""
import os
from pathlib import Path
import subprocess
from archive_io import sha256
from source_lock import dump


def bash_path():
    value = os.environ.get('OREACH_MSYS2_BASH', '')
    path = Path(value)
    if not value or not path.is_absolute() or path.name.lower() != 'bash.exe':
        raise RuntimeError('需要从 UCRT64 shell 导出 OREACH_MSYS2_BASH=$(cygpath -am /usr/bin/bash.exe)')
    for name in ('bash.exe', 'cygpath.exe', 'pacman.exe', 'pacman-key', 'msys-2.0.dll'):
        if not (path.parent / name).is_file():
            raise RuntimeError(f'不是完整的 MSYS2 工具目录：{path.parent / name}')
    return path


def native_path(path):
    cygpath = bash_path().with_name('cygpath.exe')
    return Path(subprocess.check_output([str(cygpath), '-am', str(path)], text=True).strip())


def verify_signature(signature, payload, logs):
    bash = bash_path()
    # 绝对解释器 + 同安装目录的 POSIX 命令；参数独立传入，不拼接 shell 文本。
    command = [str(bash), '--noprofile', '--norc', '-c',
               'export PATH=/ucrt64/bin:/usr/bin; exec /usr/bin/pacman-key --verify "$1" "$2"',
               'media-signature', str(signature), str(payload)]
    logs.mkdir(parents=True, exist_ok=True)
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding='utf-8', errors='replace')
    (logs / (payload.name + '.log')).write_text(result.stdout, encoding='utf-8', newline='\n')
    dump(logs / (payload.name + '.json'), {'command': command, 'returncode': result.returncode,
         'payload_sha256': sha256(payload), 'signature_sha256': sha256(signature)})
    print(result.stdout, end='', flush=True)
    result.check_returncode()
    return sha256(signature)
