# SPDX-License-Identifier: AGPL-3.0-only
"""严格应用文本 unified diff，不使用 Git，不容许上下文漂移。"""
from pathlib import Path
import re
from archive_io import safe_path, sha256


def apply_patch(root, patch, expected):
    if sha256(patch) != expected:
        raise ValueError(f'补丁哈希不匹配：{patch}')
    lines = Path(patch).read_bytes().splitlines(keepends=True)
    lines = [x.replace(b'\r\n', b'\n') for x in lines]
    changes = {}
    i = 0
    while i < len(lines):
        if not lines[i].startswith(b'--- '):
            if lines[i].startswith((b'GIT binary patch', b'Binary files', b'rename from', b'copy from')):
                raise ValueError('只支持文本 unified diff')
            i += 1
            continue
        old = lines[i][4:].split(b'\t')[0].strip().decode()
        i += 1
        if i >= len(lines) or not lines[i].startswith(b'+++ '):
            raise ValueError('补丁缺少 +++ 头')
        new = lines[i][4:].split(b'\t')[0].strip().decode()
        i += 1
        def path(name):
            if name == '/dev/null':
                return None
            if not name.startswith(('a/', 'b/')):
                raise ValueError('补丁路径需要 a/ 或 b/ 前缀')
            return str(safe_path(name[2:]))
        oldpath, newpath = path(old), path(new)
        if oldpath and newpath and oldpath != newpath:
            raise ValueError('补丁不支持隐式重命名')
        name = oldpath or newpath
        if not name or name in changes:
            raise ValueError('补丁重复修改同一文件')
        target = Path(root) / name
        if target.is_symlink() or not target.resolve().is_relative_to(Path(root).resolve()):
            raise ValueError('补丁路径越界')
        if not oldpath and target.exists():
            raise ValueError('新文件已存在')
        original = target.read_bytes().splitlines(keepends=True) if oldpath else []
        result, cursor, hunks = [], 0, 0
        while i < len(lines) and lines[i].startswith(b'@@ '):
            m = re.match(rb'@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@', lines[i])
            if not m:
                raise ValueError('补丁 hunk 头无效')
            oldstart, oldcount, newstart, newcount = [int(x) if x is not None else 1 for x in m.groups()]
            start = oldstart - 1 if oldcount else oldstart
            if start < cursor or start > len(original):
                raise ValueError('补丁 hunk 越界')
            result.extend(original[cursor:start]); cursor = start
            if len(result) != (newstart - 1 if newcount else newstart):
                raise ValueError('补丁新文件位置不匹配')
            i += 1
            before, after = [], []
            while i < len(lines) and (len(before) < oldcount or len(after) < newcount) and lines[i][:1] in (b' ', b'+', b'-'):
                op, content = lines[i][:1], lines[i][1:]
                i += 1
                if i < len(lines) and lines[i].startswith(b'\\ No newline'):
                    content = content.rstrip(b'\n'); i += 1
                if op != b'+': before.append(content)
                if op != b'-': after.append(content)
            if len(before) != oldcount or len(after) != newcount or original[cursor:cursor + oldcount] != before:
                raise ValueError(f'补丁上下文不匹配：{name}:{oldstart}')
            result.extend(after); cursor += oldcount; hunks += 1
        if not hunks:
            raise ValueError('补丁没有 hunk')
        result.extend(original[cursor:])
        if not newpath and result:
            raise ValueError('删除文件补丁没有删除所有内容')
        changes[name] = b''.join(result) if newpath else None
    if not changes:
        raise ValueError('补丁没有可应用的文本修改')
    for name, content in changes.items():
        target = Path(root) / name
        if content is None:
            target.unlink()
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(content)
