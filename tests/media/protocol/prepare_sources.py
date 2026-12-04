# SPDX-License-Identifier: AGPL-3.0-only
"""复制46已校验的源码树并严格应用本任务补丁；不编译、不修改输入树。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil

ROOT = Path(__file__).resolve().parents[3]
SERIES = ROOT / 'third_party/media/patches/moonlight'

def apply(root, patch):
    lines = patch.read_text(encoding='utf-8').splitlines(keepends=True)
    i = 1 if lines and lines[0] == '# SPDX-License-Identifier: GPL-3.0-only\n' else 0
    while i < len(lines):
        if not lines[i].startswith('--- a/'):
            raise ValueError(f'非法补丁头: {patch}:{i + 1}')
        old_name = lines[i][6:].strip()
        i += 1
        new_name = lines[i][6:].strip()
        if old_name != new_name or '..' in Path(new_name).parts:
            raise ValueError('补丁路径必须保持不变且不能越界')
        target = root / new_name
        original = target.read_text(encoding='utf-8').splitlines(keepends=True)
        result, cursor = [], 0
        i += 1
        while i < len(lines) and lines[i].startswith('@@'):
            m = re.match(r'@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@', lines[i])
            if not m:
                raise ValueError('非法hunk')
            start = int(m[1]) - 1
            if start < cursor:
                raise ValueError('hunk顺序无效')
            result.extend(original[cursor:start])
            cursor = start
            consumed = produced = 0
            i += 1
            while i < len(lines) and not lines[i].startswith(('@@', '--- a/')):
                line = lines[i]
                if line[:1] in (' ', '-'):
                    if cursor >= len(original) or original[cursor] != line[1:]:
                        raise ValueError(f'固定源码与补丁不匹配: {new_name}:{cursor + 1}')
                    cursor += 1
                    consumed += 1
                if line[:1] in (' ', '+'):
                    result.append(line[1:])
                    produced += 1
                if line[:1] not in (' ', '-', '+'):
                    raise ValueError('非法补丁行')
                i += 1
            if consumed != int(m[2] or 1) or produced != int(m[4] or 1):
                raise ValueError('hunk计数不一致')
        result.extend(original[cursor:])
        target.write_text(''.join(result), encoding='utf-8', newline='\n')

def prepare(sources, output, json_source=None):
    if output.exists():
        raise ValueError('输出目录已存在；使用新的独立构建目录')
    for name in ('moonlight-common-c', 'moonlight-embedded'):
        shutil.copytree(sources / name, output / name)
    common = output / 'moonlight-common-c'
    for sub, package in (('enet', 'enet-98dbb897ac'), ('nanors', 'nanors-a9b1636f9c')):
        target = common / sub
        if not target.exists() or not any(target.iterdir()):
            if target.exists():
                target.rmdir()
            shutil.copytree(sources / package, target)
    for required in ('enet/include/enet/enet.h', 'nanors/rs.c', 'nanors/deps/obl/oblas_common.c'):
        if not (common / required).is_file():
            raise ValueError(f'固定子模块缺失: {required}')
    patches = []
    for name in (SERIES / 'series').read_text().splitlines():
        if not name or name.startswith('#'):
            continue
        patch = SERIES / name
        apply(output, patch)
        patches.append({'path': name, 'sha256': hashlib.sha256(patch.read_bytes()).hexdigest()})
    if json_source:
        shutil.copytree(json_source, output / 'nlohmann-json')
    (output / 'oreach-protocol-patches.json').write_text(json.dumps({'schema': 1, 'patches': patches}, indent=2)+'\n', encoding='utf-8')
    return patches

if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--sources', type=Path, required=True, help='46输出目录下的sources/')
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--json-source', type=Path)
    a = p.parse_args()
    print(json.dumps(prepare(a.sources.resolve(), a.output.resolve(), a.json_source), indent=2))
