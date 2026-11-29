# SPDX-License-Identifier: AGPL-3.0-only
"""云端来源与测试结果校验；只解析/归档文件，不生成网络成功结果。"""
from __future__ import annotations
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tarfile
import tomllib

ORNOVA_SHA = '959f725ab9547e41a704ad4ebacf94ab6ae60847'
RUST = '1.100.1'
GO = '1.27.1'
PYTHON = '3.12.8'


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def dump(path: Path, value: object) -> None:
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def output(command: list[str], cwd: Path) -> str:
    return subprocess.check_output(command, cwd=cwd, text=True, stderr=subprocess.STDOUT).strip()


def sources(source: Path, expected_oreach: str, evidence: Path) -> dict:
    if not re.fullmatch('[0-9a-f]{40}', expected_oreach):
        raise ValueError('Oreach必须使用本次事件的完整SHA')
    revisions = {}
    for name, expected in [('Chenova-Oreach', expected_oreach), ('Chenova-Ornova', ORNOVA_SHA)]:
        repo = source / name
        actual = output(['git', 'rev-parse', 'HEAD'], repo)
        if actual != expected or output(['git', 'status', '--porcelain'], repo):
            raise ValueError(f'{name}不是固定SHA的干净检出')
        revisions[name] = actual
    dump(evidence / 'source-revisions.json', revisions)
    return revisions


def archive(workspace: Path, native: Path, evidence: Path) -> None:
    hashes = {}
    with tarfile.open(evidence / 'sources.tar.gz', 'w:gz') as bundle:
        for prefix, folder in [('workspace', workspace), ('tsnet', native)]:
            for path in sorted(folder.rglob('*')):
                if path.is_file():
                    name = prefix + '/' + path.relative_to(folder).as_posix()
                    hashes[name] = sha(path)
                    bundle.add(path, arcname=name, recursive=False)
    dump(evidence / 'sources-sha256.json', hashes)


def check_lock(seed: Path, resolved: Path, approved: Path) -> None:
    def registry(path):
        packages = tomllib.loads(path.read_text(encoding='utf-8'))['package']
        return {(p['name'], p['version'], p.get('source'), p.get('checksum'))
                for p in packages if p.get('source')}
    extra = registry(resolved) - registry(seed)
    unapproved = extra - registry(approved)
    if unapproved:
        raise ValueError(f'解析产生主引擎锁未固定依赖来源: {sorted(unapproved)}')


def test_summary(log: Path, required: set[str]) -> dict:
    text = log.read_text(encoding='utf-8')
    summary = re.search(r'test result: ok\. (\d+) passed; 0 failed; (\d+) ignored;.*? (\d+) filtered out', text)
    passed = set(re.findall(r'^test ([\w:]+) \.\.\. ok$', text, re.M))
    if not summary or int(summary[1]) == 0 or int(summary[2]) or int(summary[3]):
        raise ValueError(f'{log.name}没有完整非空通过记录')
    if not required <= passed:
        raise ValueError(f'{log.name}缺少必测用例: {sorted(required - passed)}')
    return {'passed': int(summary[1]), 'ignored': 0, 'filtered': 0, 'tests': sorted(passed)}


def checksums(evidence: Path) -> None:
    files = sorted(p for p in evidence.rglob('*') if p.is_file() and p.name != 'SHA256SUMS')
    (evidence / 'SHA256SUMS').write_text(''.join(
        f'{sha(p)}  {p.relative_to(evidence).as_posix()}\n' for p in files), encoding='utf-8')
