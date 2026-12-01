# SPDX-License-Identifier: AGPL-3.0-only
"""只复制源码并精确应用固定补丁；不调用 Git、构建器或媒体程序。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil


def stage(source: Path, output: Path, patches: Path) -> None:
    manifest = json.loads(Path(__file__).with_name('upstream-hashes.json').read_text())
    if source.resolve() == output.resolve() or source.resolve() in output.resolve().parents:
        raise ValueError('output must be outside the upstream checkout')
    for name, digest in manifest['normalized_lf_sha256'].items():
        text = (source / name).read_text(encoding='utf-8')
        if hashlib.sha256(text.encode()).hexdigest() != digest:
            raise ValueError(f'fixed Sunshine source mismatch: {name}')
    output.mkdir(parents=True, exist_ok=True)
    shutil.copytree(source / 'src', output / 'src', dirs_exist_ok=True)
    if (source / 'third-party').is_dir():
        shutil.copytree(source / 'third-party', output / 'third-party', dirs_exist_ok=True)
    shutil.copy2(source / 'LICENSE', output / 'LICENSE')
    for name, digest in manifest.get('patch_sha256', {}).items():
        if hashlib.sha256((patches / name).read_bytes()).hexdigest() != digest:
            raise ValueError(f'controlled Android patch mismatch: {name}')
    for patch in (patches / 'series').read_text().splitlines():
        if not patch or patch.startswith('#'):
            continue
        lines = (patches / patch).read_text(encoding='utf-8').splitlines(True)
        cursor = 1 if lines and lines[0] == '# SPDX-License-Identifier: GPL-3.0-only\n' else 0
        while cursor < len(lines):
            if not lines[cursor].startswith('--- a/'):
                raise ValueError('unexpected patch header')
            name = lines[cursor][6:].strip()
            if lines[cursor + 1] != '+++ b/' + name + '\n' or '..' in Path(name).parts:
                raise ValueError('invalid patch target')
            target = output / name
            original = target.read_text(encoding='utf-8').splitlines(True)
            result, consumed = [], 0
            cursor += 2
            while cursor < len(lines) and lines[cursor].startswith('@@ '):
                match = re.match(r'@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@', lines[cursor])
                if not match:
                    raise ValueError('invalid hunk')
                start = int(match[1]) - 1
                result.extend(original[consumed:start]); consumed = start; cursor += 1
                old_count = new_count = 0
                while cursor < len(lines) and not lines[cursor].startswith(('@@ ', '--- a/')):
                    line = lines[cursor]; cursor += 1
                    if line[0] in ' -':
                        if consumed >= len(original) or original[consumed] != line[1:]:
                            raise ValueError(f'patch context mismatch: {name}:{consumed + 1}')
                        consumed += 1; old_count += 1
                    if line[0] in ' +':
                        result.append(line[1:]); new_count += 1
                if old_count != int(match[2] or 1) or new_count != int(match[4] or 1):
                    raise ValueError('hunk length mismatch')
            result.extend(original[consumed:])
            target.write_text(''.join(result), encoding='utf-8', newline='\n')
    for name, digest in manifest.get('patched_lf_sha256', {}).items():
        if hashlib.sha256((output / name).read_text(encoding='utf-8').encode()).hexdigest() != digest:
            raise ValueError(f'patched Android source mismatch: {name}')
    (output / '.oreach-android-patched').write_text(manifest['revision'] + '\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--patches', type=Path, required=True)
    args = parser.parse_args()
    stage(args.source, args.output, args.patches)
