# SPDX-License-Identifier: AGPL-3.0-only
"""绑定MSYS2工具和官方信任库；验签使用独立的只读公钥快照。"""
from contextlib import contextmanager
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from archive_io import sha256
from source_lock import dump


def bash_path():
    value = os.environ.get('OREACH_MSYS2_BASH', '')
    path = Path(value)
    if not value or not path.is_absolute() or path.name.lower() != 'bash.exe':
        raise RuntimeError('需要从 UCRT64 shell 导出 OREACH_MSYS2_BASH=$(cygpath -am /usr/bin/bash.exe)')
    for name in ('bash.exe', 'cygpath.exe', 'pacman.exe', 'pacman-conf.exe', 'pacman-key', 'gpg.exe', 'msys-2.0.dll'):
        if not (path.parent / name).is_file():
            raise RuntimeError(f'不是完整的 MSYS2 工具目录：{path.parent / name}')
    return path


def native_path(path):
    cygpath = bash_path().with_name('cygpath.exe')
    return Path(subprocess.check_output([str(cygpath), '-am', str(path)], text=True).strip())


def msys_command(script, *args):
    # 工具均来自同一个安装目录；路径通过独立参数传入，禁止拼入shell文本。
    return [str(bash_path()), '--noprofile', '--norc', '-c',
            'export PATH=/usr/bin:/ucrt64/bin MSYSTEM=UCRT64 MAKEPKG_LIBRARY=/usr/share/makepkg LC_ALL=C; ' + script,
            'media-signature', *(str(arg) for arg in args)]


def logged_run(command, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding='utf-8', errors='replace')
    path.write_text(result.stdout, encoding='utf-8', newline='\n')
    dump(path.with_suffix('.json'), {'command': command, 'returncode': result.returncode})
    print(result.stdout, end='', flush=True)
    return result


@contextmanager
def verification_keyring(logs):
    """仅复制官方公钥与信任数据库，不复制私钥、不修改系统pacman密钥环。"""
    command = msys_command('exec /usr/bin/pacman-conf --config /etc/pacman.conf GPGDir')
    source = native_path(subprocess.check_output(command, text=True).strip())
    with tempfile.TemporaryDirectory(prefix='oreach-msys2-verifier-') as directory:
        keyring = Path(directory)
        records = {}
        for name in ('pubring.gpg', 'trustdb.gpg'):
            path = source / name
            if not path.is_file() or not path.stat().st_size:
                raise RuntimeError(f'官方MSYS2信任库缺失：{path}')
            shutil.copy2(path, keyring / name)
            records[name] = sha256(path)
        # pacman 6.1.0-31的VERIFY权限分支要求lock-never，--init却不会设置。
        # 快照由本进程顺序读取，禁止自动取钥/更新信任库，沿用官方PGP信任链。
        (keyring / 'gpg.conf').write_text(
            'lock-never\nno-auto-check-trustdb\nno-auto-key-retrieve\ntrust-model pgp\n', encoding='utf-8', newline='\n')
        dump(logs / 'keyring.json', {'source': str(source), 'public_files': records,
                                   'config_sha256': sha256(keyring / 'gpg.conf')})
        logged_run(msys_command('set -e; /usr/bin/pacman -Q pacman gnupg msys2-keyring; '
                                '/usr/bin/gpg --version; /usr/bin/pacman-key --version'),
                   logs / 'tools.log').check_returncode()
        yield keyring


def verify_signature(signature, payload, logs, *, keyring):
    script = ('set -e; keyring=$(/usr/bin/cygpath -au "$1"); '
              'signature=$(/usr/bin/cygpath -au "$2"); payload=$(/usr/bin/cygpath -au "$3"); ')
    command = msys_command(script + 'exec /usr/bin/pacman-key --gpgdir "$keyring" --verify "$signature" "$payload"',
                           keyring, signature, payload)
    result = logged_run(command, logs / (payload.name + '.log'))
    record = {'command': command, 'returncode': result.returncode,
              'payload_sha256': sha256(payload), 'signature_sha256': sha256(signature)}
    dump(logs / (payload.name + '.json'), record)
    result.check_returncode()
    # 上游6.1.0-31在检查PIPESTATUS[0]后丢失[1]，单独读取GnuPG机器状态验证信任。
    trust_command = msys_command(script + 'exec /usr/bin/gpg --homedir "$keyring" --batch --no-auto-key-retrieve '
                                '--status-fd 1 --verify "$signature" "$payload"', keyring, signature, payload)
    trust = logged_run(trust_command, logs / (payload.name + '.trust.log'))
    statuses = {line.split()[1] for line in trust.stdout.splitlines()
                if line.startswith('[GNUPG:] ') and len(line.split()) > 1}
    record.update(trust_returncode=trust.returncode, gpg_status=sorted(statuses))
    dump(logs / (payload.name + '.json'), record)
    trust.check_returncode()
    if 'VALIDSIG' not in statuses or not statuses.intersection({'TRUST_FULLY', 'TRUST_ULTIMATE'}):
        raise ValueError(f'签名没有通过官方密钥环的完整信任检查：{payload.name}')
    return record['signature_sha256']
