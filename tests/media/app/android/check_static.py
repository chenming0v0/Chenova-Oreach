#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""纯文件/语法/合同检查；不加载应用、不编译、不启动媒体或网络。"""
import argparse
import ast
import hashlib
import importlib
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dependency-path', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    sys.path.insert(0, str(args.dependency_path))
    from tree_sitter import Language, Parser
    parsers = {suffix: Parser(Language(importlib.import_module(module).language())) for suffix, module in
               [('.kt', 'tree_sitter_kotlin'), ('.java', 'tree_sitter_java'), ('.cpp', 'tree_sitter_cpp'), ('.rs', 'tree_sitter_rust')]}
    root = Path(__file__).resolve().parents[4]
    files = sorted({p for area in ['androidApp', 'engine/host/android/java', 'engine/client/android/java',
                                  'engine/ffi/src/android_assembly', 'engine/ffi/src/platform', 'tests/media/app/android']
                    for p in (root / area).rglob('*') if p.is_file() and not any(v in p.parts for v in ('build', '.cxx', '__pycache__'))}
                   | {root / 'engine/ffi/src/lib.rs'})
    errors, hashes, parsed = [], {}, 0
    for path in files:
        data = path.read_bytes()
        name = path.relative_to(root).as_posix()
        hashes[name] = hashlib.sha256(data).hexdigest()
        if b'\r' in data or data.startswith(b'\xef\xbb\xbf') or not data.endswith(b'\n') or re.search(rb'[ \t]+\n', data):
            errors.append(f'{name}: 行尾或空白错误')
        if path.suffix in parsers:
            # JNIEXPORT/JNICALL 由 NDK jni.h 定义，语法解析器不展开预处理宏。
            syntax = data.replace(b'JNIEXPORT ', b'').replace(b'JNICALL', b'') if path.suffix == '.cpp' else data
            tree = parsers[path.suffix].parse(syntax)
            def visit(node):
                if node.type == 'ERROR' or node.is_missing:
                    errors.append(f'{name}:{node.start_point.row + 1}: {node.type}')
                for child in node.children:
                    visit(child)
            visit(tree.root_node)
            parsed += 1
        elif path.suffix == '.py':
            ast.parse(data)
        elif path.suffix == '.xml':
            ET.fromstring(data)
    header = (root / 'engine/native/include/oreach_media_v1.h').read_text()
    bridge = (root / 'androidApp/src/main/cpp/registry_jni.cpp').read_text()
    for function in ['register_surface', 'unregister_surface', 'register_capture', 'unregister_capture']:
        symbol = f'oreach_media_{function}_v1'
        assert symbol in header and symbol in bridge
    api = (root / 'engine/ffi/src/android_assembly/api.rs').read_text()
    lib = (root / 'engine/ffi/src/lib.rs').read_text()
    for method in ['configure_platform_android', 'android_media_take_route', 'android_media_status',
                   'android_media_start', 'android_media_interrupt', 'android_media_release', 'android_media_is_authorized']:
        assert re.search(r'pub fn ' + method + r'\b', api), method
    assembly = '\n'.join(p.read_text() for p in (root / 'engine/ffi/src/android_assembly').glob('*.rs'))
    assert assembly.count('engine.take_media_transport(') == 1
    assert 'new_quic_readers' in assembly and 'received_offer' in assembly
    assert not re.search(r'\.authorize\(|\.authorize_media\(|canonicalize\(', assembly)
    lifecycle = (root / 'engine/ffi/src/android_assembly/lifecycle.rs').read_text()
    authorized = lifecycle.split('pub(super) fn authorized(')[1].split('pub(super) fn interrupt(')[0]
    for token in ['validate_token', 'job.check()', 'binding.current(engine)', 'job.context']:
        assert token in authorized, token
    assert 'serde_json' not in authorized and 'snapshot' not in authorized
    main = (root / 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/MainActivity.kt').read_text()
    assert 'mediaPlatform = applicationState.mediaPort' in main and 'AndroidMediaContent' in main
    assert not any(b'PendingAndroidMediaIntegration' in p.read_bytes() for p in files if p.suffix == '.kt')
    frozen = {'contracts/media-v1.md': '8e2fd9c68c70576ffe6b7ae3fa99f59a6b525702db1432df73e3a2834dc2a3a7',
              'engine/native/include/oreach_media_v1.h': '9c8756f1ac35ad92ec86fe9a4f8ddbd4b61fecc7c774e5ab150ff4ed33e30885'}
    for name, digest in frozen.items():
        assert hashlib.sha256((root / name).read_bytes()).hexdigest() == digest, name
    for method in ['configure_platform_tailscale', 'configure_platform_official', 'shutdown_media', 'media_offer', 'platform_token']:
        assert re.search(r'pub fn ' + method + r'\b', lib), method
    result = {'kind': 'static-only', 'files': len(files), 'syntax_trees': parsed, 'errors': errors,
              'compiled': False, 'device_run': False, 'hashes': hashes}
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({k: v for k, v in result.items() if k != 'hashes'}, ensure_ascii=False))
    if errors:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
