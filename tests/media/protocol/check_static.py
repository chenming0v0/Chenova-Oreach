# SPDX-License-Identifier: AGPL-3.0-only
"""纯Python静态检查；不启动CMake/Cargo/编译器。"""
import argparse
import ast
import ctypes
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import sys
import tomllib

ROOT = Path(__file__).resolve().parents[3]
FROZEN = {
    'contracts/media-v1.md': '8e2fd9c68c70576ffe6b7ae3fa99f59a6b525702db1432df73e3a2834dc2a3a7',
    'engine/native/include/oreach_media_v1.h': '9c8756f1ac35ad92ec86fe9a4f8ddbd4b61fecc7c774e5ab150ff4ed33e30885',
    'engine/media-api/schema/media-v1.schema.json': '0126f0d3eb8bde732ccd58d13e6aaf21dfec54caa0bd1ae5ba46bbbc85efe4d1',
    'engine/media-api/src/backend.rs': '426baddf0672acb5cef9f360a420d001b79bcc042d42542813bcbae00ec5cb7d',
}

def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m

def check(dependencies=None, patched=None):
    sys.dont_write_bytecode = True
    for path, digest in FROZEN.items():
        assert hashlib.sha256((ROOT/path).read_bytes()).hexdigest() == digest, f'冻结合同变化: {path}'
    roots = [ROOT/'engine/media-client', ROOT/'third_party/media/patches/moonlight', ROOT/'tests/media/protocol']
    paths = sorted(p for r in roots for p in r.rglob('*') if p.is_file() and '__pycache__' not in p.parts)
    manifest = []
    for path in paths:
        raw = path.read_bytes()
        assert b'\r' not in raw and not raw.startswith(b'\xef\xbb\xbf'), f'行尾/BOM: {path}'
        text = raw.decode('utf-8')
        if path.suffix != '.patch':
            assert all(line.rstrip()==line for line in text.splitlines()), f'尾随空白: {path}'
        if path.suffix == '.py':
            ast.parse(text)
        if path.suffix == '.toml':
            tomllib.loads(text)
        manifest.append({'path': path.relative_to(ROOT).as_posix(), 'sha256': hashlib.sha256(raw).hexdigest(), 'lines': len(text.splitlines())})
    native = (ROOT/'engine/media-client/native/client_bridge.c').read_text()
    header = (ROOT/'engine/native/include/oreach_media_v1.h').read_text()
    symbols = sorted(set(re.findall(r'oreach_media_client_\w+_v1(?=\()', header)))
    for symbol in symbols:
        assert len(re.findall(r'OM_EXPORT int32_t OREACH_MEDIA_CALL '+symbol+r'\(', native)) == 1, symbol
    assert len(symbols) == 12
    callbacks = (ROOT/'engine/media-client/native/callbacks.c').read_text()
    assert 'OREACH_MEDIA_EVENT_FRAME_PRESENTED' not in callbacks
    assert 'du->bufferList' in callbacks and 'au.size()==(size_t)du->fullLength' in callbacks
    assert callbacks.index('if(!data && size==0) return;') < callbacks.index('if(size<=0 || !data)'), '音频丢包标记不得触发停止'
    http = (ROOT/'engine/media-client/native/gamestream_http.c').read_text()
    assert 'CURLOPT_SSL_VERIFYPEER,1L' in http and 'CRYPTO_memcmp' in http
    assert 'CURLOPT_SSL_VERIFYPEER,0' not in http
    session = (ROOT/'engine/media-client/src/session.rs').read_text()
    assert session.index('pairing::arm(') < session.index('client.authenticate(')
    assert 'client.launch(' in session and 'client.library.start' in session
    assert not any('register_surface_v1(' in p.read_text() for p in (ROOT/'engine/media-client').rglob('*.rs'))
    module = load('protocol_abi', ROOT/'tests/media/protocol/native_client.py')
    layouts = {}
    for name, size in [('Bytes',24), ('Buffer',32), ('Context',32), ('Error',56), ('Event',104), ('VideoFrame',104), ('AudioPacket',80), ('VideoSink',64), ('AudioSink',64), ('Secrets',40), ('Events',24)]:
        typ = getattr(module, name)
        assert ctypes.sizeof(typ) == size, name
        layouts[name] = {'size': size, 'align': ctypes.alignment(typ), 'offsets': {n: getattr(typ,n).offset for n, _ in typ._fields_}}
    syntax = []
    if dependencies:
        sys.path.insert(0, str(dependencies))
        from tree_sitter import Language, Parser
        import tree_sitter_cpp, tree_sitter_c, tree_sitter_rust
        for path in paths:
            if path.suffix not in ('.c', '.h', '.rs'):
                continue
            source = path.read_bytes()
            lang = tree_sitter_rust if path.suffix == '.rs' else tree_sitter_c if path.name == 'protocol_client.c' else tree_sitter_cpp
            source = re.sub(rb'\b(OM_EXPORT|OREACH_MEDIA_CALL)\b', b'', source)
            source = source.replace(b'#ifdef __cplusplus\nextern "C" {\n#endif', b'extern "C" {').replace(b'#ifdef __cplusplus\n}\n#endif', b'}')
            tree = Parser(Language(lang.language())).parse(source)
            def walk(node):
                assert node.type != 'ERROR' and not node.is_missing, (str(path), node.type, node.start_point)
                for child in node.children:
                    walk(child)
            walk(tree.root_node)
            syntax.append(path.relative_to(ROOT).as_posix())
        if patched:
            for name in ['moonlight-embedded/libgamestream/client.c', 'moonlight-embedded/libgamestream/xml.c', 'moonlight-embedded/libgamestream/mkcert.c', 'moonlight-common-c/src/Connection.c']:
                path = patched/name
                tree = Parser(Language(tree_sitter_c.language())).parse(path.read_bytes().replace(b"XMLCALL ", b""))
                walk(tree.root_node)
                syntax.append(name)
    return {'frozen_contracts': 'unchanged', 'native_symbols': symbols, 'layouts': layouts, 'syntax_checked': syntax, 'files': manifest}

if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--dependency-path', type=Path)
    p.add_argument('--patched-sources', type=Path)
    p.add_argument('--output', type=Path)
    a = p.parse_args()
    result = check(a.dependency_path, a.patched_sources)
    if a.output:
        a.output.write_text(json.dumps(result, indent=2)+'\n', encoding='utf-8')
    print(json.dumps({'files': len(result['files']), 'syntax_files': len(result['syntax_checked']), 'abi_symbols': len(result['native_symbols']), 'frozen_contracts': result['frozen_contracts']}, indent=2))
