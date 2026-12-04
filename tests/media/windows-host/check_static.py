# SPDX-License-Identifier: AGPL-3.0-only
"""静态接线检查，不调用 Cargo/CMake/编译器。"""
import argparse
import ast
import json
from pathlib import Path
import re
import tomllib


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[3])
    args = parser.parse_args()
    root = args.root
    backend = root / 'engine/host/windows'
    checks = []
    manifest = tomllib.loads((backend / 'Cargo.toml').read_text())
    for item in manifest.get('test', []) + manifest.get('example', []):
        assert (backend / item['path']).is_file(), item['path']
    assert (backend / manifest['dependencies']['oreach-media-api']['path'] / 'Cargo.toml').is_file()
    checks.append('Cargo 局部 test/example/path 依赖存在')
    worker = (backend / 'src/worker.rs').read_text(encoding='utf-8')
    for name in ('capabilities', 'prepare', 'arm_pairing', 'submit_pairing_pin', 'cancel_pairing', 'interrupt', 'stop'):
        assert re.search(r'fn\s+' + name + r'\s*\(', worker), name
    checks.append('冻结 HostBackend 方法齐全')
    paths = [backend, root / 'tests/media/windows-host', root / 'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/media/host']
    counts = {}
    for folder in paths:
        for file in folder.rglob('*'):
            if not file.is_file() or '__pycache__' in file.parts:
                continue
            raw = file.read_bytes()
            assert b'\r' not in raw and not raw.startswith(b'\xef\xbb\xbf'), str(file)
            if file.suffix != '.patch':
                assert all(line == line.rstrip() for line in raw.splitlines()), str(file)
            if file.suffix == '.py':
                ast.parse(raw)
            elif file.suffix == '.json':
                json.loads(raw)
            counts[file.suffix] = counts.get(file.suffix, 0) + 1
    checks.append('UTF-8/LF、无 BOM/尾空白；Python AST、JSON、TOML')
    print(json.dumps({'status': 'passed', 'scope': 'static_only', 'checks': checks, 'files': counts}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
