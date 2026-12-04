# SPDX-License-Identifier: AGPL-3.0-only
"""纯静态检查，不启动编译器、应用、模拟器或 Git 写操作。"""
import argparse
import ast
import importlib.util
import json
from pathlib import Path
import re
import sys
import tomllib
import unittest
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sunshine', type=Path, required=True)
    parser.add_argument('--scratch', type=Path, required=True)
    parser.add_argument('--tree-sitter-path', type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    host = root / 'engine/host/android'
    patches = root / 'third_party/media/patches/sunshine-android'
    kotlin = root / 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/host'
    instrument = root / 'androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media/host'
    files = [p for folder in [host, patches, kotlin, instrument, Path(__file__).parent] if folder.exists()
             for p in folder.rglob('*') if p.is_file() and '__pycache__' not in p.parts]
    files += [root/'androidApp/src/main/res/xml/oreach_remote_accessibility.xml',
              root/'androidApp/src/main/res/values/media_host_strings.xml']
    media = kotlin.parent
    files += [media/name for name in ['AndroidStreamConfiguration.kt', 'AndroidMediaPort.kt', 'MediaCoordinator.kt', 'MediaState.kt']]
    files += [root/'engine/client/android/java/io/github/chenming0v0/oreach/media/client'/name
              for name in ['MoonlightCapabilities.java', 'MoonlightDecoder.java']]
    files += [instrument.parent/'AndroidStreamConfigurationTest.kt']
    for path in files:
        data = path.read_bytes()
        assert b'\r' not in data and not data.startswith(b'\xef\xbb\xbf'), f'LF/UTF8: {path}'
        text = data.decode('utf-8')
        if path.suffix != '.patch':
            assert all(line == line.rstrip() for line in text.splitlines()), f'trailing whitespace: {path}'
        if path.suffix == '.py': ast.parse(text, filename=str(path))
        if path.suffix == '.json': json.loads(text)
        if path.suffix == '.toml': tomllib.loads(text)
        if path.suffix == '.xml': ET.fromstring(text)
    header = (root/'engine/native/include/oreach_media_v1.h').read_text()
    implementation = (host/'native/sunshine_core_adapter.cpp').read_text()
    export = (host/'native/export.map').read_text()
    pattern = r'\boreach_media_android_host_\w+_v1\b'
    public = set(re.findall(pattern, header))
    assert len(public) == 10 and public == set(re.findall(pattern, export)) == set(re.findall(pattern, implementation))
    # 使用调用方已有的精确参数签名；这里只核对文本绑定的一致性。
    required = {'eventsType':'()Ljava/lang/Class;', 'prepare':'(JJJZZ)Ljava/lang/String;', 'isAuthorized':'()Z',
                'readVideo':'(Ljava/nio/ByteBuffer;[J)I', 'requestSyncFrame':'()V', 'configureStream':'(IIII)Ljava/lang/String;',
                'readAudio':'(Ljava/nio/ByteBuffer;I)I', 'input':'(JJIDDI[B)Z'}
    native = '\n'.join(p.read_text() for p in (host/'native').glob('*.cpp'))
    bridge = (kotlin/'HostCaptureBridge.kt').read_text()
    for name, descriptor in required.items():
        assert f'"{name}","{descriptor}"' in native, name
        assert re.search(r'\bfun\s+'+name+r'\s*\(', bridge), name
    for name in ['releaseInput','interrupt','stopAndJoin']: assert f'fun {name}(' in bridge
    stream_spec = importlib.util.spec_from_file_location('stream_config_contract', Path(__file__).with_name('test_stream_config.py'))
    stream_module = importlib.util.module_from_spec(stream_spec); stream_spec.loader.exec_module(stream_module)
    result = unittest.TextTestRunner(verbosity=1).run(unittest.defaultTestLoader.loadTestsFromModule(stream_module))
    assert result.wasSuccessful(), 'stream configuration static contract'
    manifest = (host/'native/source-manifest.cmake').read_text()
    assert all(name in manifest for name in 'nvhttp httpcommon rtsp stream crypto input network config file_handler logging globals stat_trackers'.split())
    for name in ['main.cpp','video.cpp','audio.cpp','process.cpp','display_device.cpp','system_tray.cpp','confighttp.cpp']:
        assert not re.search(r'(?<![\w_])'+re.escape(name), manifest), name
    spec = importlib.util.spec_from_file_location('android_stage', host/'stage_upstream.py')
    module = importlib.util.module_from_spec(spec); spec.loader.exec_module(module)
    module.stage(args.sunshine, args.scratch/'sunshine-android-static', patches)
    syntax_count = 0
    if args.tree_sitter_path: sys.path.insert(0, str(args.tree_sitter_path))
    from tree_sitter import Parser, Language
    import tree_sitter_cpp, tree_sitter_java, tree_sitter_rust, tree_sitter_kotlin
    languages = {'.cpp':tree_sitter_cpp,'.h':tree_sitter_cpp,'.c':tree_sitter_cpp,'.java':tree_sitter_java,
                 '.rs':tree_sitter_rust,'.kt':tree_sitter_kotlin}
    for path in files:
        if path.suffix not in languages or path.name=='abi_smoke.c': continue
        # JNICALL 是 NDK 头提供的宏，语法树不执行预处理。
        tree = Parser(Language(languages[path.suffix].language())).parse(path.read_bytes().replace(b'JNICALL ',b''))
        assert not tree.root_node.has_error, f'syntax tree: {path}'
        syntax_count += 1
    print(json.dumps({'kind':'static-source-check','files':len(files),'syntax_trees':syntax_count,
        'host_abi_exports':len(public),'patch_applied':True,'built':False,'device_run':False}, ensure_ascii=False))


if __name__ == '__main__': main()
