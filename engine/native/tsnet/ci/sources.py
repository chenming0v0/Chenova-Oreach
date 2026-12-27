# SPDX-License-Identifier: AGPL-3.0-only
"""归档当前目标实际使用的 Go 模块、UDP 扩展与许可证。"""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile
from go import GO, ROOT, prepare


def objects(raw):
    decoder = json.JSONDecoder()
    while raw.strip():
        raw = raw.lstrip()
        value, end = decoder.raw_decode(raw)
        yield value
        raw = raw[end:]


def files(source):
    for path in sorted(source.rglob('*')):
        if path.is_file() and not any(p in ('build', 'dist', 'target', '.git', '__pycache__') for p in path.relative_to(source).parts):
            yield path, path.relative_to(source)


def collect(output):
    modfile = prepare()
    command = [GO, 'list', '-mod=readonly', '-modfile=' + str(modfile)]
    packages = objects(subprocess.check_output(command + ['-deps', '-json', '.'], cwd=ROOT, text=True))
    used = sorted({p['Module']['Path'] for p in packages if p.get('Module')})
    modules = objects(subprocess.check_output(command + ['-m', '-json', *used], cwd=ROOT, text=True))
    output.mkdir(parents=True, exist_ok=True)
    inventory = []
    with zipfile.ZipFile(output / 'go-sources.zip', 'w', zipfile.ZIP_DEFLATED, strict_timestamps=False) as archive:
        for index, module in enumerate(modules):
            source = Path(module.get('Replace', module)['Dir'])
            key = f'{index:04d}'
            licenses = []
            for path, relative in files(source):
                archive.write(path, f'modules/{key}/{relative.as_posix()}')
                if path.name.lower().startswith(('license', 'licence', 'copying', 'notice', 'patents', 'copyright')):
                    destination = output / 'licenses/go' / key / relative
                    destination.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(path, destination)
                    licenses.append(relative.as_posix())
            inventory.append({'path': module['Path'], 'version': module.get('Version'), 'directory': key,
                              'udp_extension': bool(module.get('Replace')), 'license_files': licenses})
        goroot = Path(subprocess.check_output([GO, 'env', 'GOROOT'], text=True).strip())
        for name in ('src', 'LICENSE', 'PATENTS', 'VERSION', 'go.env'):
            path = goroot / name
            if path.is_dir():
                for item, relative in files(path):
                    archive.write(item, f'go-toolchain/{name}/{relative.as_posix()}')
            elif path.is_file():
                archive.write(path, 'go-toolchain/' + name)
        license_file = ROOT.parents[2] / 'LICENSE'
        archive.write(license_file, 'LICENSE')
    (output / 'licenses/go-runtime').mkdir(parents=True, exist_ok=True)
    shutil.copy2(goroot / 'LICENSE', output / 'licenses/go-runtime/LICENSE')
    (output / 'go-modules.json').write_text(json.dumps(inventory, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    for name in ('go.mod', 'go.sum', 'NOTICE.md'):
        shutil.copy2(ROOT / name, output / name)


if __name__ == '__main__':
    collect(Path(sys.argv[1]).resolve())
