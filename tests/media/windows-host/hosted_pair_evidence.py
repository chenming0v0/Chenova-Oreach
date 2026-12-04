# SPDX-License-Identifier: AGPL-3.0-only
"""在原 437 全部门槛上追加真实双 JVM、生产输入组件与 OS 反馈验收。"""
import json
import os
from pathlib import Path
from stream_change_evidence import require, verify_directory
from run_stream_change import digest, read


def key_messages(observation, code, message):
    return sum(item['repeat'] for item in observation['keyboard_messages']
               if item['wparam'] == code and item['message'] == message)


def verify_input(result, events, media_rows, os_pid):
    require(result['kind'] == 'shared-controller-production-mapper-os' and result['retired'] is True,
            '未完成生产输入组件验收/退休')
    require(len(result['rows']) == len(media_rows) == 2, '输入双切证据缺失')
    require([v['sequence'] for v in events] == list(range(1, len(events) + 1)), '输入记录缺失或乱序')
    by_sequence = {v['sequence']: v for v in events}
    observed_identity = None
    for row, media in zip(result['rows'], media_rows):
        require(row['request_id'] == media['status']['request_id'] and row['to_epoch'] > row['from_epoch'],
                '输入 epoch 未随实际交易推进')
        for name, epoch in (('stale_events', row['from_epoch']), ('paused_events', None)):
            references = row[name]
            require(len(references) == 2 and references[0] < references[1], '缺少按下/释放 Mapper 事件')
            code = row['stale_key'] if name == 'stale_events' else row['paused_key']
            for ref, down in zip(references, (True, False)):
                event = by_sequence[ref]
                body = event['body']
                require(event['kind'] == 'mapper_event' and 'DesktopInputMapper' in body['listener'] and
                        body['epoch'] == epoch and body['key_code'] == code and body['down'] is down,
                        '没有经过当前真实 Mapper 监听器/epoch')
        forbidden = {row['stale_key'], row['paused_key']}
        sent = [event['body']['payload'] for event in events if event['kind'] == 'queue_send']
        require(not any(item.get('virtual_key') in forbidden for payload in sent for item in payload['events']),
                '旧排队或暂停输入穿过生产队列')
        requests = [e for e in events if e['kind'] == 'controller_request' and
                    e['body']['operation'] == 'media.stream.change' and e['body']['payload'].get('request_id') == row['request_id']]
        require(len(requests) == 1, '实际 change 没有经过共享 controller 的传输观察')
        change_sequence = requests[0]['sequence']
        release_requests = [e for e in events if e['kind'] == 'controller_request' and e['body']['operation'] == 'media.input' and
                            e['body']['payload']['events'] == [{'kind': 'release_all'}] and
                            row['stale_events'][-1] < e['sequence'] < change_sequence]
        require(len(release_requests) == 1, 'controller 没有在 change 前释放旧输入')
        release = release_requests[0]
        replies = [e for e in events if e['kind'] == 'controller_reply' and e['body']['operation'] == 'media.input' and
                   release['sequence'] < e['sequence'] < row['paused_events'][0]]
        require(len(replies) == 1 and replies[0]['body']['response'] == media['release_all'] and
                media['release_all']['accepted_count'] == 1, 'ReleaseAll 原始确认缺失')
        require(row['paused_events'][-1] < change_sequence, '暂停输入没有在 change 之前接受隔离检查')
        pressed, released, resumed = (row[k] for k in ('pressed', 'released', 'resumed'))
        for observation in (pressed, released, resumed):
            key = tuple(observation[k] for k in ('pid', 'hwnd', 'nonce'))
            require(observation['pid'] == os_pid and observation['hwnd'] > 0 and observation['nonce'] and
                    observation['trace_truncated'] is False and observation['focused'] is True, '缺少真实 host OS 窗口身份/焦点/完整消息')
            if observed_identity is None:
                observed_identity = key
            require(key == observed_identity, 'OS 反馈窗口在切换中被替换')
            require(not any(m['wparam'] in forbidden for m in observation['keyboard_messages']), 'host 收到了旧 epoch/暂停按键')
        require(pressed['shift_pressed'] is True and released['shift_pressed'] is False and released['buttons_down'] == 0 and
                released['key_up'] > pressed['key_up'], '暂停前实际按住的 Shift 未由 ReleaseAll 释放')
        require(resumed['frame'] >= released['frame'] and resumed['shift_pressed'] is False and resumed['buttons_down'] == 0,
                '恢复后按键/鼠标没有释放')
        for message in (0x100, 0x101):
            require(key_messages(resumed, row['fresh_key'], message) > key_messages(released, row['fresh_key'], message),
                    '恢复后真实 host 没收到新按键按下/释放')
        fresh = [e for e in events if e['kind'] == 'queue_send' and e['body']['epoch'] == row['to_epoch'] and
                 any(v.get('virtual_key') == row['fresh_key'] for v in e['body']['payload']['events'])]
        require(fresh and all(e['sequence'] > change_sequence and e['body']['response']['accepted_count'] ==
                             len(e['body']['payload']['events']) for e in fresh), '恢复输入没有经过生产队列完整发送')
    pressed, released = result['final_pressed'], result['final_released']
    require(tuple(released[k] for k in ('pid', 'hwnd', 'nonce')) == observed_identity and
            tuple(pressed[k] for k in ('pid', 'hwnd', 'nonce')) == observed_identity and
            pressed['shift_pressed'] is True and released['shift_pressed'] is False and released['buttons_down'] == 0 and
            released['key_up'] > pressed['key_up'] and released['trace_truncated'] is False, '最终 Stop 没有实际释放按住输入')
    require(any(e['kind'] == 'queue_send' and e['body']['epoch'] is None and
                e['body']['payload']['events'] == [{'kind': 'release_all'}] and
                e['body']['response']['accepted_count'] == 1 for e in events), '缺少退休后的生产队列最终释放')
    return dict(status='passed', switches=2, scope='shared-controller-production-surface-mapper-queue-host-os')


def verify_hosted_pair(output, source_sha, require_passed=True):
    output = Path(output)
    pair = read(output / 'pair.json')
    if os.environ.get('GITHUB_ACTIONS') == 'true':
        for key, variable in (('source_sha', 'GITHUB_SHA'), ('run_id', 'GITHUB_RUN_ID'), ('run_attempt', 'GITHUB_RUN_ATTEMPT')):
            require(pair.get(key) == os.environ.get(variable), '归档不是当前真实 source/run/attempt：' + key)
    require(pair['source_sha'] == source_sha and pair['topology'] == 'github-hosted-windows-same-machine-two-jvms-quic-loopback',
            '双进程来源或拓扑不符')
    if require_passed:
        require(pair['status'] == 'passed' and pair['auxiliary_cleanup'] == 'passed' and pair['cleanup_errors'] == [],
                '双端验收或辅助资源回收未完成')
        expected = {}
        for line in (output / 'SHA256SUMS').read_text(encoding='utf-8').splitlines():
            value, name = line.split('  ', 1)
            require(name not in expected, '重复校验和')
            expected[name] = value
        actual = {p.relative_to(output).as_posix(): digest(p) for p in output.rglob('*') if p.is_file() and p.name != 'SHA256SUMS'}
        require(actual == expected, '完整双端归档摘要不符')
    processes = pair['processes']
    require(processes['status'] == 'processes_completed' and processes['forced'] == [] and processes['cleanup_errors'] == [],
            '双 JVM 正常关闭未完成或发生强杀')
    require(set(processes['processes']) == {'host', 'client'}, '没有启动两个独立 Engine 进程')
    pids = [processes['processes'][role]['pid'] for role in ('host', 'client')]
    require(len(set(pids)) == 2 and all(type(v) is int and v > 0 for v in pids), '两端不是不同 JVM 进程')
    require(set(pair['identities']) == {'host', 'client'} and len(set(pair['identities'].values())) == 2,
            '两端身份未隔离')
    for role in ('host', 'client'):
        runner = read(output / role / 'runner.json')
        native = read(output / role / f'{role}-result.json')
        for key in ('source_sha', 'run_id', 'run_attempt'):
            require(runner[key] == pair[key], '双端 source/run/attempt 不同')
        require(runner['pid'] == native['pid'] == processes['processes'][role]['pid'] and
                runner['runtime_manifest_sha256'] == pair['runtime_manifest_sha256'], 'JVM/Engine/运行包绑定不符')
        for name, expected in runner['artifacts'].items():
            path = (output / role / name).resolve()
            require(path.is_relative_to((output / role).resolve()) and digest(path) == expected, '双端原始文件封存不符：' + name)
        closed = read(output / role / 'closed-snapshot.json')
        require(closed['phase'] == 'closed' and closed['context']['session_id'] == native['session_id'], '原始 Stop 快照未关闭同一 session')
    client = output / 'client'
    runner = read(client / 'runner.json')
    ack = (client / runner['ack_log']).resolve()
    original = verify_directory(client, output / 'host', ack, source_sha)
    header = json.loads(ack.read_text(encoding='utf-8').splitlines()[0])
    require(header['route_kind'] == 'quic', '原始 Auth ACK 不来自 QUIC')
    client_snapshot = read(client / 'initial-snapshot.json')
    host_snapshot = read(output / 'host/initial-snapshot.json')
    endpoints = [v['route']['endpoint'] for v in (client_snapshot, host_snapshot)]
    require(all(v['route']['kind'] == 'quic' for v in (client_snapshot, host_snapshot)), '实际路由不是 QUIC')
    require(endpoints[0] != endpoints[1], '同机 client 代理与 Sunshine 本地端点冲突')
    base = endpoints[1]['base_port']
    require(type(base) is int and 6 <= base <= 65514, '实际 host base_port 无效')
    ports = dict(http=base, https=base-5, rtsp=base+21, video=base+9, control=base+10, audio=base+11)
    for endpoint, address in zip(endpoints, ('127.0.0.2', '127.0.0.1')):
        require(endpoint['address'] == address and endpoint['base_port'] == base and endpoint.get('ports') == ports,
                '实际六通道端点没有保留 Windows 地址隔离与同 base 映射')
    initial = read(client / 'surface-initial.json')
    media = read(client / 'client-result.json')
    require(all(all(row[k] == initial[k] for k in ('authorization_id', 'surface_id', 'hwnd')) for row in media['rows']),
            '初次到双切之间 Surface/HWND/批准变化')
    events = [json.loads(line) for line in (client / 'input-events.jsonl').read_text(encoding='utf-8').splitlines()]
    original['input'] = verify_input(read(client / 'input-result.json'), events, media['rows'], pair['os_window_pid'])
    original['topology'] = pair['topology']
    return original
