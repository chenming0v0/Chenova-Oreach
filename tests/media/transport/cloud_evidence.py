# SPDX-License-Identifier: AGPL-3.0-only
"""云端来源与测试结果校验；只解析/归档文件，不生成网络成功结果。"""
from __future__ import annotations
import json
from pathlib import Path
import re
import subprocess
import tarfile
import tomllib

ORNOVA_SHA = 'b48125bf327183d352675bf034823ddd6eb9312f'
RUST = '1.100.1'
GO = '1.27.4'
PYTHON = '3.12.8'

STREAM_TESTS = {
    'unit': {
        'tests::mtu_headers_and_queue_budgets_follow_frozen_contract',
        'stream_epoch_codec::v1_and_v2_envelopes_keep_exact_layout_and_revision',
        'stream_epoch_codec::strict_stream_header_preserves_fragment_tail_and_legacy_rejection',
        'stream_epoch_codec::queued_payload_keeps_enqueue_revision_and_cancel_cannot_reopen_it',
        'tests::tailnet_host_video_socket_keeps_keyframe_burst_before_first_read',
    },
    'budget': {'v2_fixed_packet_mtu_uses_eighteen_bytes_without_shrinking'},
    'quic': {
        'quic_same_lease_two_switches_new_sources_fixed_ports_and_single_reader',
        'quic_proofs_are_bound_current_and_cannot_revive_close',
        'quic_close_and_revocation_win_activation_races',
        'quic_strict_headers_and_wrong_epoch_never_connect_host',
        'quic_legacy_default_keeps_wire_v1_and_rejects_stream_control',
        'quic_connection_events_keep_original_key_and_session_failure_is_terminal',
        'quic_owned_readers_constructor_reuses_dispatcher_after_switch',
        'quic_real_host_io_failure_remains_session_terminal',
    },
    'tailnet': {
        'stream_epoch_tailnet::tailnet_same_lease_two_switches_keep_ports_and_mtu18',
        'stream_epoch_tailnet::tailnet_stale_packet_cannot_capture_new_peer_port',
        'stream_epoch_tailnet::tailnet_mtu18_rejects_oversize_and_close_is_final',
    },
}


def file_size(path: Path) -> int:
    return path.stat().st_size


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
    sizes = {}
    with tarfile.open(evidence / 'sources.tar.gz', 'w:gz') as bundle:
        for prefix, folder in [('workspace', workspace), ('tsnet', native)]:
            for path in sorted(folder.rglob('*')):
                if path.is_file():
                    name = prefix + '/' + path.relative_to(folder).as_posix()
                    sizes[name] = file_size(path)
                    bundle.add(path, arcname=name, recursive=False)
    dump(evidence / 'source-sizes.json', sizes)


def check_lock(seed: Path, resolved: Path, approved: Path) -> None:
    def registry(path):
        packages = tomllib.loads(path.read_text(encoding='utf-8'))['package']
        return {(p['name'], p['version'], p.get('source'), p.get('checksum'))
                for p in packages if p.get('source')}
    extra = registry(resolved) - registry(seed)
    unapproved = extra - registry(approved)
    if unapproved:
        raise ValueError(f'解析产生主引擎锁未固定依赖来源: {sorted(unapproved)}')


def test_summary(log: Path, required: set[str], *, filtered: int = 0) -> dict:
    """逐项、汇总和过滤数必须一致；显式分组只允许过滤其他已登记组。"""
    text = log.read_text(encoding='utf-8')
    summaries = re.findall(r'^test result: (.+)$', text, re.M)
    summary = re.fullmatch(
        r'ok\. (\d+) passed; 0 failed; 0 ignored; 0 measured; (\d+) filtered out;.*',
        summaries[0]) if len(summaries) == 1 else None
    passed = re.findall(r'^test ([\w:]+) \.\.\. ok$', text, re.M)
    if (not required or not summary or int(summary[1]) != len(required)
            or int(summary[2]) != filtered or len(passed) != len(required)
            or set(passed) != required):
        raise ValueError(f'{log.name}逐项测试/数量/零失败忽略/过滤数不匹配')
    return {'passed': len(passed), 'ignored': 0, 'filtered': filtered, 'tests': sorted(passed)}


def checksums(evidence: Path) -> None:
    files = sorted(p for p in evidence.rglob('*') if p.is_file() and p.name != 'SIZES.txt')
    (evidence / 'SIZES.txt').write_text(''.join(
        f'{file_size(p)}  {p.relative_to(evidence).as_posix()}\n' for p in files), encoding='utf-8')
