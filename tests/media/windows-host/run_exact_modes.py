# SPDX-License-Identifier: AGPL-3.0-only
"""仅云端：真实受控 Sunshine probe、30基线/码率与逐档接受或明确拒绝。"""
import argparse
import json
import os
from pathlib import Path
import time
from run_lifecycle import Harness
from run_protocol_os import Client, NativeError, configuration, arm, pair, pin_request, completed, CLIENT_ID
from stream_probe_evidence import RATES, check_snapshot, check_stream


def run(args):
    args.output.mkdir(parents=True, exist_ok=False)
    state = args.output / 'host-state'
    state.mkdir()
    report = dict(scope='configure_and_idr_not_throughput', status='failed', cases=[], skips=0)
    report.update({key: os.environ.get(env) for key, env in {
        'source_sha': 'GITHUB_SHA', 'run_id': 'GITHUB_RUN_ID', 'run_attempt': 'GITHUB_RUN_ATTEMPT',
        'repository': 'GITHUB_REPOSITORY'}.items()})
    host = client = None
    log = (args.output / 'harness-errors.log').open('w', encoding='utf-8')
    try:
        host = Harness(args.harness, args.install, state, args.base, log)
        store = {'gamestream/v1/local/client_unique_id': CLIENT_ID.encode()}
        previous_pid = None
        cases = [(30, budget) for budget in (8000, 2000, 14000, 20000)] + [(fps, 8000) for fps in RATES[1:]]
        for index, (fps, budget) in enumerate(cases):
            ready = host.prepare()
            snapshot = host.command('snapshot')['result']
            table = check_snapshot(snapshot)
            # 此套回归专测 720p 兼容档，按该尺寸的帧率评估结果。
            table = dict(table, max_fps=next((c['max_fps'] for c in ready['offer']['codecs']
                if (c['max_width'], c['max_height']) == (1280, 720)), 0))
            pid = snapshot['diagnostics']['pid']
            if pid == previous_pid or table['round'] != 1 or snapshot['diagnostics']['stream_modes']['stream'] is not None:
                raise AssertionError('重启没有清除旧进程/轮次/配置证据')
            previous_pid = pid
            config = configuration(args.base, ready['offer']['server_certificate_sha256'])
            config.update(context=dict(media_id=9, wire_media_id=2, session_id='local-os-harness', generation=1),
                          endpoint=ready['endpoint'], offer=ready['offer'])
            config['options'].update(width=1280, height=720, fps=fps, bitrate_kbps=budget, audio='muted')
            checked = host.command('validate_options', final=lambda v: True, options=config['options'])
            case = dict(fps=fps, budget_kbps=budget, probe=table, status='failed')
            report['cases'].append(case)
            if fps > table['max_fps']:
                if checked.get('error', {}).get('code') != 'unsupported':
                    raise AssertionError('未支持档位未由真实v1校验明确拒绝')
                case.update(status='passed', result='explicitly_rejected', error=checked['error'])
                host.command('stop')
                continue
            if checked.get('error'):
                raise AssertionError(checked['error'])
            client = Client(args.library, store)
            client.configure(config)
            if index == 0:
                attempt = 'exact-probe-baseline'
                arm(host, attempt, '3141')
                host.command('pin', request=pin_request(attempt, '3141'))
                pair(client, '3141', attempt)
                completed(host, attempt, True)
            else:
                host.command('bind_local')
                pair(client, '0000', f'exact-mode-{index}')
            client.launch()
            client.call('start', client.handle)
            if not client.frame_ready.wait(15):
                raise AssertionError('已发布模式未产生真实编码访问单元')
            deadline = time.monotonic() + 10
            while True:
                observed = host.command('snapshot')['result']
                stream = observed['diagnostics']['stream_modes']['stream']
                if stream is not None:
                    break
                if time.monotonic() >= deadline:
                    raise AssertionError('会话没有实际编码配置观察')
                time.sleep(.05)
            actual = check_stream(observed, fps, budget, table['round'])
            case.update(status='passed', result='session_configured_and_access_unit', actual=actual,
                        pid=pid, observed=observed)
            client.close()
            client = None
            host.command('stop')
            stopped = host.command('snapshot')['result']
            if stopped['prepared'] is not None or stopped['diagnostics']['stream_modes'] is not None:
                raise AssertionError('停止后仍发布旧证据')
        report['status'] = 'passed'
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        for resource in (client, host):
            if resource is not None:
                try:
                    resource.close()
                except Exception as error:
                    report['cleanup_error'] = str(error)
                    report['status'] = 'failed'
        log.close()
        (args.output / 'exact-modes.json').write_text(json.dumps(report, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    if report['status'] != 'passed':
        raise RuntimeError('真实模式验证或清理失败')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    for name in ('harness', 'install', 'library', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--base', type=int, default=48989)
    args = parser.parse_args()
    if os.name != 'nt' or os.environ.get('CI', '').lower() not in ('true', '1'):
        parser.error('只允许真正云端 Windows CI 运行')
    if not all(getattr(args, k).is_absolute() for k in ('harness', 'install', 'library', 'output')):
        parser.error('要求绝对路径')
    run(args)
