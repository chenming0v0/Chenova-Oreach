#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""只读静态检查：行尾、JNI 描述符、固定 ABI 声明与源文件语法。不会编译或运行媒体。"""
import argparse
import ast
import importlib
import json
import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
ROOTS = [REPO / 'engine/client/android', Path(__file__).parent,
         REPO / 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/client',
         REPO / 'androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media/client',
         REPO / 'androidApp/src/androidTest/java/io/github/chenming0v0/oreach/media/client']


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dependency-path', type=Path)
    args = parser.parse_args()
    if args.dependency_path:
        sys.path.insert(0, str(args.dependency_path))
    from tree_sitter import Language, Parser
    parsers = {extension: Parser(Language(importlib.import_module('tree_sitter_' + language).language()))
               for extension, language in [('.java', 'java'), ('.kt', 'kotlin'), ('.cpp', 'cpp'), ('.hpp', 'cpp'), ('.rs', 'rust')]}
    count, errors = 0, []
    for base in ROOTS:
        for path in base.rglob('*'):
            if not path.is_file() or path.suffix not in {*parsers, '.py', '.md', '.toml', '.txt', '.sh'}:
                continue
            data = path.read_bytes()
            upstream = 'vendor/moonlight-android' in path.as_posix()
            if not upstream and (b'\r' in data or data.startswith(b'\xef\xbb\xbf') or any(line.rstrip() != line for line in data.splitlines())):
                errors.append(f'{path}: CRLF/BOM/trailing whitespace')
            if path.suffix == '.py':
                ast.parse(data, filename=str(path))
            if path.suffix in parsers:
                source = re.sub(rb'\bJNIEXPORT\b|\bJNICALL\b', b'', data) if path.suffix == '.cpp' else data
                tree = parsers[path.suffix].parse(source)
                nodes = [tree.root_node]
                while nodes:
                    node = nodes.pop()
                    if node.type == 'ERROR' or node.is_missing:
                        errors.append(f'{path}:{node.start_point}: {node.type}')
                    nodes.extend(node.children)
            count += 1
    java = ROOTS[0] / 'java/io/github/chenming0v0/oreach/media/client'
    signatures = {}
    names = {'void': 'V', 'int': 'I', 'long': 'J', 'boolean': 'Z', 'String': 'Ljava/lang/String;',
             'Surface': 'Landroid/view/Surface;', 'ByteBuffer': 'Ljava/nio/ByteBuffer;',
             'StreamOutputObservation': 'Lio/github/chenming0v0/oreach/media/client/StreamOutputObservation;',
             'StreamAudioBinding': 'Lio/github/chenming0v0/oreach/media/client/NativeBridge$StreamAudioBinding;'}
    for class_name in ['NativeBridge']:
        source = (java / (class_name + '.java')).read_text(encoding='utf-8')
        pattern = r'(?:public|private)\s+(?:static\s+)?(?:native\s+)?(void|int|long|boolean|String)\s+(\w+)\(([^)]*)\)'
        for result, name, params in re.findall(pattern, source):
            parameters = ''.join(names[p.strip().split()[0]] for p in params.split(',') if p.strip())
            signatures[name] = '(' + parameters + ')' + names[result]
    signatures['<init>'] = '(JLandroid/view/Surface;)V'
    cpp = (ROOTS[0] / 'native/decoder_jni.cpp').read_text(encoding='utf-8')
    jni = re.findall(r'Get(?:Static)?MethodID\((?:bridge|selector), "([^"]+)", "([^"]+)"\)', cpp)
    jni += re.findall(r'const_cast<char\*>\("(nativeEvent|detachSurface)"\), const_cast<char\*>\("([^"]+)"\)', cpp)
    for method, descriptor in jni:
        if signatures.get(method) != descriptor:
            errors.append(f'JNI {method}: Java={signatures.get(method)} C++={descriptor}')
    header = (REPO / 'engine/native/include/oreach_media_v1.h').read_text(encoding='utf-8')
    implementation = (ROOTS[0] / 'native/client_android.cpp').read_text(encoding='utf-8')
    for action in ['capabilities', 'create', 'destroy']:
        symbol = f'oreach_media_android_sinks_{action}_v1'
        def params(source):
            declaration = re.search(re.escape(symbol) + r'\(([^)]*)\)', source, re.S).group(1)
            return [re.sub(r'\s+\w+$', '', p.strip()).replace(' ', '') for p in declaration.split(',')]
        if params(header) != params(implementation):
            errors.append(f'ABI signature differs: {symbol}')
    if errors:
        raise SystemExit('\n'.join(errors))
    print(json.dumps({'files_checked': count, 'jni_descriptors_checked': len(jni), 'fixed_abi_signatures_checked': 3,
                      'syntax': 'passed', 'build_or_runtime_executed': False}, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
