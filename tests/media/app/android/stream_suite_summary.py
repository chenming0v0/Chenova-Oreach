# SPDX-License-Identifier: AGPL-3.0-only
"""核对外层归档中的完整七轮流配置证据，不启动设备。"""
import hashlib
import json
from pathlib import Path


EXPECTED = [
    ('realFormalStreamConfiguration', False), ('realFormalStreamConfiguration', True),
    ('realStreamConfigurationStop', False), ('sameApprovalStreamChanges', False),
    ('sameApprovalStreamChanges', True), ('streamChangeProjectionStop', False),
    ('streamChangePhaseStop', False),
]
OPTIONS = {'stop_phase': 'awaiting_receipts', 'revoke_stage': 'input_paused', 'stream_fps': 30}


def verify(root, environment):
    root = Path(root)
    suite = json.loads((root / 'suite-status.json').read_text(encoding='utf-8'))
    binding = {key: environment[name] for key, name in (
        ('repository', 'GITHUB_REPOSITORY'), ('source_sha', 'GITHUB_SHA'),
        ('run_id', 'GITHUB_RUN_ID'), ('run_attempt', 'GITHUB_RUN_ATTEMPT'))}
    if suite.get('binding') != binding or suite.get('status') != 'passed' or suite.get('errors') != []:
        raise ValueError('流配置子suite失败或source/run/attempt不匹配')
    rows = suite.get('scenarios')
    if not isinstance(rows, list) or len(rows) != len(EXPECTED):
        raise ValueError('必须完整执行原三轮和新增四轮流配置场景')
    for row, (case, audio) in zip(rows, EXPECTED):
        if (row.get('case') != case or row.get('audio') is not audio or row.get('options') != OPTIONS
                or type(row.get('exit_code')) is not int or row['exit_code'] != 0
                or not isinstance(row.get('validation'), dict) or row['validation'].get('status') != 'passed'):
            raise ValueError('流配置场景、选项、退出码或二次归档验证不符')
        directory = root / case / f'audio-{str(audio).lower()}'
        if case == 'streamChangeProjectionStop':
            directory /= 'stage-input_paused-fps-30'
        elif case == 'streamChangePhaseStop':
            directory /= 'phase-awaiting_receipts'
        expected_files = {p.name for p in directory.iterdir() if p.is_file() and p.name != 'SHA256SUMS'}
        if 'run-status.json' not in expected_files or 'runner.log' not in expected_files:
            raise ValueError('缺少子场景实际运行记录')
        checked = set()
        for line in (directory / 'SHA256SUMS').read_text(encoding='utf-8').splitlines():
            digest, name = line.split('  ', 1)
            if name not in expected_files or name in checked or hashlib.sha256((directory / name).read_bytes()).hexdigest() != digest:
                raise ValueError('子场景归档摘要不匹配')
            checked.add(name)
        if checked != expected_files:
            raise ValueError('子场景归档摘要未覆盖完整文件')
        raw = json.loads((directory / 'run-status.json').read_text(encoding='utf-8'))
        if raw.get('status') != 'passed' or raw.get('case') != case or raw.get('audio_requested') is not audio:
            raise ValueError('子场景实际记录不匹配')
    return suite
