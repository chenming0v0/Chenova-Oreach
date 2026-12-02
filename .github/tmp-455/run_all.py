# SPDX-License-Identifier: AGPL-3.0-only
"""任务 455 临时驱动：按 interactive job 的顺序运行并归档诊断。仅用于分支云端验证，不合入 dev。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

REPO = Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--harness', type=Path, required=True)
    parser.add_argument('--inputs', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--steps', default='lifecycle,diag,exact,cached')
    parser.add_argument('--exact-rounds', type=int, default=3)
    args = parser.parse_args()
    harness, inputs, public = args.harness.resolve(), args.inputs.resolve(), args.output.resolve()
    private = Path(os.environ['RUNNER_TEMP']).resolve() / 'tmp-455-private'
    public.mkdir(parents=True, exist_ok=True)
    private.mkdir(parents=True, exist_ok=False)
    install = inputs / 'install'
    runtime = inputs / 'clients/native'
    library = runtime / 'oreach_media_client.dll'
    sunshine = install / 'resources/media/sunshine/sunshine.exe'
    env = dict(os.environ, CI='true', PATH=str(runtime) + os.pathsep + os.environ['PATH'])
    summary = {'source_sha': os.environ.get('GITHUB_SHA'), 'steps': {}}
    host = REPO / 'tests/media/windows-host'

    def execute(name, command, timeout=900):
        started = time.monotonic()
        with (public / f'{name}.log').open('w', encoding='utf-8') as log:
            try:
                code = subprocess.run([str(c) for c in command], cwd=REPO, env=env, stdout=log,
                                      stderr=subprocess.STDOUT, timeout=timeout).returncode
            except subprocess.TimeoutExpired:
                code = 'timeout'
        summary['steps'][name] = {'exit_code': code, 'seconds': round(time.monotonic() - started, 2)}
        print(name, summary['steps'][name], flush=True)
        return code

    def keep(source, target, names):
        target.mkdir(parents=True, exist_ok=True)
        for name in names:
            for path in source.glob(name):
                if path.is_file():
                    shutil.copy2(path, target / path.name)

    selected = args.steps.split(',')
    common = ['--harness', harness, '--install', install]
    if 'lifecycle' in selected:
        execute('lifecycle', [sys.executable, '-B', host / 'run_lifecycle.py', *common,
                              '--output', private / 'lifecycle'])
        keep(private / 'lifecycle', public / 'lifecycle', ['lifecycle.json', 'harness-errors.log'])
    if 'diag' in selected:
        execute('diag', [sys.executable, '-B', REPO / '.github/tmp-455/diag_ports.py', *common,
                         '--library', library, '--output', private / 'diag'])
        keep(private / 'diag', public / 'diag', ['diag.json', 'harness-errors.log', 'sunshine-*.log'])
    if 'exact' in selected:
        for index in range(1, args.exact_rounds + 1):
            execute(f'exact-{index}', [sys.executable, '-B', host / 'run_exact_modes.py', *common,
                                       '--library', library, '--output', private / f'exact-{index}'])
            keep(private / f'exact-{index}', public / f'exact-{index}', ['exact-modes.json', 'harness-errors.log'])
    if 'cached' in selected:
        raw = private / 'cached'
        execute('cached', [sys.executable, '-B', REPO / 'tests/media/protocol/cached_restart_native.py',
                           '--library', library, '--sunshine', sunshine, '--output', raw,
                           '--source-sha', os.environ['GITHUB_SHA']])
        keep(raw, public / 'cached', ['evidence.json'])
        keep(raw / 'private-host', public / 'cached', ['host.log', 'sunshine.conf'])
    (public / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
