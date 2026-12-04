# SPDX-License-Identifier: AGPL-3.0-only
"""严格在内存应用已锁定的文本补丁，返回实际结果；不改上游目录。"""
import hashlib
from pathlib import PurePosixPath
import re


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def apply(files, patch):
    lines = patch.decode('utf-8').splitlines(keepends=True)
    changed = []
    i = 1 if lines[0].startswith('# SPDX-') else 0
    while i < len(lines):
        if not lines[i].startswith('--- '):
            raise ValueError('补丁旧文件头缺失')
        old = lines[i][4:].strip()
        if i + 1 >= len(lines) or not lines[i + 1].startswith('+++ b/'):
            raise ValueError('补丁新文件头缺失')
        name = lines[i + 1][6:].strip()
        if PurePosixPath(name).is_absolute() or '..' in PurePosixPath(name).parts:
            raise ValueError('补丁路径越界')
        if old not in ('a/' + name, '/dev/null') or any(v['path'] == name for v in changed):
            raise ValueError('补丁文件头不匹配或重复')
        if old == '/dev/null' and name in files:
            raise ValueError('补丁新增文件已存在')
        raw = files[name] if old != '/dev/null' else b''
        original = raw.decode('utf-8').splitlines(keepends=True)
        result, cursor, hunks = [], 0, 0
        i += 2
        while i < len(lines) and lines[i].startswith('@@ '):
            m = re.match(r'@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@', lines[i])
            if not m:
                raise ValueError('补丁hunk头无效')
            oldstart, oldcount, newstart, newcount = [int(v) if v is not None else 1 for v in m.groups()]
            start = oldstart - 1 if oldcount else oldstart
            if not cursor <= start <= len(original):
                raise ValueError('补丁hunk越界')
            result.extend(original[cursor:start])
            if len(result) != (newstart - 1 if newcount else newstart):
                raise ValueError('补丁新文件位置不匹配')
            cursor, consumed, produced = start, 0, 0
            i += 1
            while i < len(lines) and not lines[i].startswith(('@@ ', '--- ')):
                line = lines[i]
                i += 1
                if line[0] not in ' +-':
                    raise ValueError('补丁hunk内容无效')
                if line[0] in ' -':
                    if cursor >= len(original) or original[cursor] != line[1:]:
                        raise ValueError(f'补丁上下文不匹配: {name}:{cursor + 1}')
                    cursor += 1
                    consumed += 1
                if line[0] in ' +':
                    result.append(line[1:])
                    produced += 1
            if (consumed, produced) != (oldcount, newcount):
                raise ValueError('补丁hunk数量不匹配')
            hunks += 1
        if not hunks:
            raise ValueError('补丁没有hunk')
        result.extend(original[cursor:])
        files[name] = ''.join(result).encode('utf-8')
        changed.append({'path': name, 'before': digest(raw), 'after': digest(files[name])})
    if not changed:
        raise ValueError('补丁无内容')
    return changed
