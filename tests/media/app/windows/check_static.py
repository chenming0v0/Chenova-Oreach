# SPDX-License-Identifier: AGPL-3.0-only
"""只读取文件并解析源码，不编译、不导入应用、不执行媒体测试。"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import sys
import tomllib


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dependency-path', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    sys.path.insert(0, str(args.dependency_path))
    from tree_sitter import Language, Parser
    import tree_sitter_kotlin
    import tree_sitter_rust
    parsers = {'.kt': Parser(Language(tree_sitter_kotlin.language())), '.rs': Parser(Language(tree_sitter_rust.language()))}
    root = Path(__file__).resolve().parents[4]
    desktop = root / 'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop'
    files = [root / 'engine/ffi/src/lib.rs', root / 'desktopApp/build.gradle.kts']
    files += list((root / 'engine/ffi/src/assembly').glob('*.rs'))
    files += [desktop / name for name in ['Main.kt', 'DesktopWindow.kt', 'DesktopEnginePort.kt', 'DesktopDiagnostics.kt', 'DesktopMediaSecrets.kt', 'DesktopPlatformConfiguration.kt']]
    files += list((desktop / 'media/app').glob('*.kt'))
    files += [desktop / 'media/client' / name for name in ['DesktopInputMapper.kt', 'DesktopMediaLifecycle.kt', 'DesktopMediaView.kt']]
    files += list((root / 'desktopApp/src/test').rglob('*.kt'))
    files += [p for p in Path(__file__).parent.iterdir() if p.is_file() and p.suffix in ['.py', '.toml', '.json', '.md']]
    evidence = {}; fallback = []
    for path in files:
        content = path.read_bytes()
        assert not content.startswith(b'\xef\xbb\xbf') and b'\r' not in content, path
        text = content.decode('utf-8')
        assert content.endswith(b'\n') and all(line.rstrip() == line for line in text.splitlines()), path
        if path.suffix == '.py': ast.parse(text, filename=str(path))
        if path.suffix == '.toml': tomllib.loads(text)
        if path.suffix == '.json': json.loads(text)
        if path.suffix in parsers:
            syntax = parsers[path.suffix].parse(content)
            if syntax.root_node.has_error and path.name == 'DesktopInputMapper.kt':
                # 54已记录的长类解析歧义；所有错误成员都必须独立解析通过。
                nodes = []
                def collect(node):
                    if node.type == 'ERROR' or node.is_missing:
                        while node.parent and node.type not in ['function_declaration', 'property_declaration']:
                            node = node.parent
                        nodes.append(node)
                    else:
                        for child in node.children: collect(child)
                collect(syntax.root_node)
                for node in nodes: assert not parsers['.kt'].parse(node.text).root_node.has_error, (path, node.start_point)
                fallback.append(str(path.relative_to(root)))
            else:
                assert not syntax.root_node.has_error, path
        evidence[path.relative_to(root).as_posix()] = hashlib.sha256(content).hexdigest()
    windows = (root / 'engine/ffi/src/assembly/windows.rs').read_text(encoding='utf-8')
    assert 'GameStreamProxy::new_quic_readers' in windows and 'GameStreamProxy::new_quic(' not in windows
    assert 'WindowsSinkFactory' in windows and 'MoonlightClient::new' in windows and 'WindowsHost::new' in windows
    assert 'native_input: false' in windows
    api = (root / 'engine/ffi/src/assembly/api.rs').read_text(encoding='utf-8')
    assert 'user_confirmed: bool' in api and 'peer(&expected_peer_key, user_confirmed)' in api
    assert 'surface_id: Option<u64>' in api
    window = (desktop / 'DesktopWindow.kt').read_text(encoding='utf-8')
    assert 'OreachApp(engine, secrets' in window and 'MediaWindow(' in window and 'open-remote-media' in window
    result = {'status': 'static-only-passed', 'compiled': False, 'media_executed': False,
              'kotlin_member_parse_fallback': fallback, 'files': evidence}
    args.output.write_text(json.dumps(result, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    print(json.dumps({k: v for k, v in result.items() if k != 'files'}, ensure_ascii=False))
    print(f'{len(evidence)} files checked')


if __name__ == '__main__':
    main()
