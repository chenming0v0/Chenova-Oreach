# SPDX-License-Identifier: AGPL-3.0-only
"""只复制源码并精确应用固定补丁；不调用 Git、构建器或媒体程序。"""
import argparse
import subprocess
from pathlib import Path
import re
import shutil


def stage(source: Path, output: Path, patches: Path) -> None:
    revision = '738edb646494753fed1a4e4155389ae8e6e11fba'
    if source.resolve() == output.resolve() or source.resolve() in output.resolve().parents:
        raise ValueError('output must be outside the upstream checkout')
    output.mkdir(parents=True, exist_ok=True)
    shutil.copytree(source / 'src', output / 'src', dirs_exist_ok=True)
    if (source / 'third-party').is_dir():
        shutil.copytree(source / 'third-party', output / 'third-party', dirs_exist_ok=True)
    shutil.copy2(source / 'LICENSE', output / 'LICENSE')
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
    host = Path(__file__).resolve().parents[1]
    subprocess.run(['patch', '--batch', '--forward', '--fuzz=0', '-p1', '-i', str(host / 'session-certificate.patch')], cwd=output, check=True)
    engine = host.parent
    for header in ('video_protection.h', 'video_fec_blocks.h', 'video_fec_rate.h'):
        shutil.copy2(host / header, output / 'src' / header)
    shutil.copy2(engine / 'video_fec_feedback.h', output / 'src/video_fec_feedback.h')
    for patch in ('video-protection.patch', 'video-feedback.patch'):
        subprocess.run(['patch', '--batch', '--forward', '--fuzz=0', '-p1', '-i', str(host / patch)], cwd=output, check=True)
    (output / '.oreach-android-patched').write_text(revision + '\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--patches', type=Path, required=True)
    args = parser.parse_args()
    stage(args.source, args.output, args.patches)
