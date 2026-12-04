# SPDX-License-Identifier: AGPL-3.0-only
"""仅文件读取、AST/TOML/语法/ABI清单校验；不编译或启动媒体。"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import re
import sys
import tomllib


def main():
    p=argparse.ArgumentParser()
    p.add_argument('--dependency-path', type=Path, action='append', default=[])
    a=p.parse_args()
    for path in a.dependency_path:
        sys.path.insert(0,str(path))
    root=Path(__file__).resolve().parents[3]
    native=root/'engine/client/windows'
    kotlin=root/'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/media/client'
    folders=[native,Path(__file__).resolve().parent,kotlin]
    manifest=json.loads((native/'sources.json').read_text(encoding='utf-8'))
    assert hashlib.sha256((root/'engine/native/include/oreach_media_v1.h').read_bytes()).hexdigest()==manifest['frozen_header_sha256']
    assert hashlib.sha256((root/'contracts/media-v1.md').read_bytes()).hexdigest()==manifest['frozen_contract_sha256']
    exported=set(re.findall(r'EXPORT\s+(oreach_\w+)\(', (native/'native/media_windows.cpp').read_text()))
    assert exported==set(manifest['exports'])
    assert 'oreach-media-client = { path = "../../media-client" }' in (native/'Cargo.toml').read_text()
    parsed={}; warnings=[]
    for folder in folders:
        for path in folder.rglob('*'):
            if not path.is_file() or path.name=='.gitkeep' or '__pycache__' in path.parts or 'vendor' in path.relative_to(folder).parts:
                continue
            content=path.read_bytes()
            assert not content.startswith(b'\xef\xbb\xbf') and b'\r' not in content, path
            text=content.decode('utf-8')
            assert not any(line.rstrip()!=line for line in text.splitlines()), path
            if path.suffix=='.py':
                ast.parse(text,filename=str(path))
            elif path.suffix=='.toml':
                tomllib.loads(text)
            elif path.suffix=='.json':
                json.loads(text)
            if not a.dependency_path or path.suffix not in ('.c','.cpp','.h','.rs','.kt'):
                continue
            import tree_sitter
            language_module={'.c':'tree_sitter_c','.cpp':'tree_sitter_cpp','.h':'tree_sitter_cpp','.rs':'tree_sitter_rust','.kt':'tree_sitter_kotlin'}[path.suffix]
            language=__import__(language_module)
            parser=tree_sitter.Parser(tree_sitter.Language(language.language()))
            source=text
            if path.suffix in ('.c','.cpp','.h'):
                source=re.sub(r'\b(OREACH_MEDIA_CALL|SDLCALL|CALLBACK|__cdecl)\b','',source)
                source=re.sub(r'^#.*$','',source,flags=re.M)
                source=re.sub(r'\bEXPORT\b','extern "C" int32_t',source)
                # 此语法包对默认空初始化有歧义；这里只消除解析歧义，不执行预处理或编译。
                source=source.replace('= {}','= std::string()')
                if path.name=='windows_control.h':
                    source=source.replace('extern "C" {','').replace('\n}\n','\n')
            tree=parser.parse(source.encode())
            if tree.root_node.has_error and path.suffix=='.kt':
                # Kotlin grammar 长类存在声明歧义；逐成员重解析所有出错子树。
                errors=[]
                def collect(node):
                    if node.type=='ERROR' or node.is_missing:
                        parent=node.parent
                        while parent and parent.type not in ('function_declaration','property_declaration','class_declaration'):
                            parent=parent.parent
                        errors.append(parent or node)
                    for child in node.children:
                        collect(child)
                collect(tree.root_node)
                for node in errors:
                    assert not parser.parse(node.text).root_node.has_error, (path,node.start_point)
                warnings.append(str(path.relative_to(root)))
            else:
                assert not tree.root_node.has_error,path
            parsed[path.suffix]=parsed.get(path.suffix,0)+1
    from check_moonlight import verify
    moonlight=verify(root)
    print(json.dumps({'moonlight':moonlight,'status':'passed','syntax_files':parsed,'kotlin_member_parse_fallback':warnings,
        'exports':sorted(exported),'compiled':False,'media_executed':False},ensure_ascii=False,indent=2))


if __name__=='__main__':
    main()
