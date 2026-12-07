# SPDX-License-Identifier: AGPL-3.0-only
"""从固定模块副本编译 TS，加入 UDP 缓冲接口；不修改全局模块缓存。"""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
GO = os.environ.get('OREACH_GO', 'go')
MODULES = {
    'gvisor.dev/gvisor': ('v0.0.0-20261117040555-0303b2605d5e', 'pkg/tcpip/adapters/gonet/oreach_udp.go', 'oreach_udp.go.in'),
    'tailscale.com': ('v1.105.0-pre.0.20261118173401-6a92f86aceb2', 'tsnet/oreach_udp.go', 'oreach_tsnet_udp.go.in'),
}


def prepare():
    work = Path(os.environ.get('OREACH_TSNET_DEPS_DIR', ROOT / 'build/udp-dependencies')).resolve()
    work.mkdir(parents=True, exist_ok=True)
    replacements = []
    for module, (version, target, extension) in MODULES.items():
        info = json.loads(subprocess.check_output(
            [GO, 'list', '-m', '-json', '-mod=readonly', module], cwd=ROOT, text=True))
        if info['Version'] != version:
            raise ValueError(module + ' 版本改变，请同步 UDP 扩展适配')
        if not info.get('Dir'):
            info = json.loads(subprocess.check_output(
                [GO, 'mod', 'download', '-json', module + '@' + version], cwd=ROOT, text=True))
        source = work / (module.replace('/', '-') + '-' + version)
        if not source.exists():
            shutil.copytree(info['Dir'], source, copy_function=shutil.copyfile)
        # copytree 会保留 Go 缓存的只读目录权限，只放开本次副本的扩展目录。
        destination = source / target
        destination.parent.chmod(destination.parent.stat().st_mode | 0o200)
        destination.write_bytes((ROOT / 'upstream' / extension).read_bytes())
        replacements.append('replace ' + module + ' => ' + json.dumps(source.as_posix()))
    modfile = work / 'tsnet.mod'
    modfile.write_text((ROOT / 'go.mod').read_text(encoding='utf-8') + '\n' + '\n'.join(replacements) + '\n', encoding='utf-8', newline='\n')
    (work / 'tsnet.sum').write_bytes((ROOT / 'go.sum').read_bytes())
    return modfile


def main():
    if len(sys.argv) < 2 or sys.argv[1] not in ('build', 'test', 'run', 'list', 'vet'):
        raise SystemExit('用法：python ci/go.py build|test|run|list|vet [Go 参数]')
    modfile = prepare()
    return subprocess.call([GO, sys.argv[1], '-modfile=' + str(modfile), *sys.argv[2:]], cwd=ROOT)


if __name__ == '__main__':
    raise SystemExit(main())
