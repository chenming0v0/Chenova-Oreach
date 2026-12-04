# SPDX-License-Identifier: AGPL-3.0-only
"""同批准双切证据验收；只读原始文件，不产生媒体回执。"""
import json
import base64
import re
import hashlib
from pathlib import Path


def require(value, detail):
    if not value:
        raise ValueError(detail)


def integer(value, minimum=0):
    return type(value) is int and minimum <= value <= 2**64 - 1


def session_events(text):
    prefix = 'OREACH_STREAM_SESSION_V2 '
    return [json.loads(line.split(prefix, 1)[1]) for line in text.splitlines() if prefix in line]


def applied(status, budget, previous):
    require(status['schema_version'] == 2 and status['outcome'] == 'applied' and status['phase'] == 'stable', '缺少最终Applied/ACK完成状态')
    require(status['current_stream_usable'] is True and status['cleanup_pending'] is False and
            status['remaining_ms'] is None and status['error'] is None and status['missing_evidence'] == [], '成功状态仍有错误或缺项')
    revision = status['stream_revision']
    require(integer(revision, 2) and status['applied_revision'] == revision == status['to_stream_revision'] and
            status['from_stream_revision'] == previous, '流revision不单调或混用了授权generation')
    options = status['requested']
    require(options == dict(width=1280, height=720, fps=30, bitrate_kbps=budget, codec='h264', bit_depth=8,
                            hdr=False, audio='stereo', packet_size=1024), '不是规定的完整720p30选项')
    h, d, p = (status['observed'][name] for name in ('host', 'decoder', 'first_presented'))
    require(all(isinstance(v, dict) for v in (h, d, p)), '缺少host/decoder/首帧观察')
    require(h['source'] == 'sunshine_encoder_session' and d['source'] == 'avcodec_receive_frame', '实际观察来源不正确')
    require(h['rtsp_budget_kbps'] == budget and integer(h['rtsp_encoder_bitrate_kbps'], 1), 'RTSP预算缺失或错绑')
    actual, accepted = h['actual'], h['accepted']
    require(actual['width'] == accepted['width'] == 1280 and actual['height'] == accepted['height'] == 720, '编码实际尺寸不匹配')
    require(integer(actual['fps_num'], 1) and integer(actual['fps_den'], 1) and
            actual['fps_num'] == 30 * actual['fps_den'] and accepted['fps'] == 30, '实际编码帧率缺项或不匹配')
    require(integer(actual['encoder_bitrate_bps'], 1) and actual['encoder_bitrate_bps'] == accepted['encoder_bitrate_bps'] == h['rtsp_encoder_bitrate_kbps'] * 1000,
            '实际编码码率不能由请求预算替代')
    require(d['visible_width'] == 1280 and d['visible_height'] == 720 and
            1280 <= d['coded_width'] <= 32767 and 720 <= d['coded_height'] <= 32767, '真实解码输出/crop不匹配')
    for name in ('sink_instance', 'decoder_serial', 'frame_index', 'pts_us'):
        require(integer(d[name], 1 if name in ('sink_instance', 'decoder_serial') else 0) and d[name] == p[name], '首帧没有匹配同一生产FrameTag')
    require(integer(p['monotonic_us'], 1) and bool(d['implementation']) and bool(h['encoder']) and bool(h['backend']), '回执缺少真实呈现时间或实现身份')
    return h, d


def verify_pair(client, host, initial, baseline, pipe, events, acks, source_sha):
    for report, role in ((client, 'client'), (host, 'host')):
        require(report['kind'] == 'windows_same_approval_engine' and report['role'] == role and
                report['source_sha'] == source_sha and report['closed'] is True and report['surface_released'] is True,
                '双端来源或完整Stop证据不符')
    require(client['session_id'] == host['session_id'] == initial['session_id'], '切换跨越了批准会话')
    require(initial['stream_revision'] == 1 and initial['capability']['can_change_current'] is True, '初始流没有实际协商v2能力')
    rows = client['rows']; require(len(rows) == 2, '必须实际执行8000→14000→8000两次切换')
    require(len(acks) == len(rows), '原始ACK缺失、重复或混入其它交易')
    require(baseline['route'] is not None and baseline['phase'] == 'streaming', '缺少初始实际route')
    route = baseline['route']; app = baseline['selected_app']; context = baseline['context']
    require(events and [e['sequence'] for e in events] == list(range(1, len(events) + 1)), '原始session观察丢失、重复或乱序')
    instances = {e['process_instance'] for e in events}; require(len(instances) == 1, '切换重建了Sunshine进程实例')
    commands = [(i, v['payload']) for i, v in enumerate(pipe) if v['direction'] == 'command']
    replies = [(i, v['payload']) for i, v in enumerate(pipe) if v['direction'] == 'reply']
    initialized = [v for _, v in commands if v['kind'] == 'initialize']
    initialize_reply = [v for _, v in replies if v['kind'] == 'initialize']
    require(len(initialized) == len(initialize_reply) == 1 and initialize_reply[0]['status'] == 'pending' and
            initialized[0]['session_id'] == client['session_id'] and initialized[0]['generation'] == context['generation'] and
            initialized[0]['wire_media_id'] == context['wire_media_id'] and initialized[0]['stream_revision'] == 1,
            '缺少当前批准的实际pipe初始化握手')
    first = [e['observation'] for e in events if e['event'] == 'configured' and e['session_serial'] == 1 and e['permit_id'] is None]
    require(first and first[0]['rtsp_budget_kbps'] == 8000 and first[0]['accepted']['width'] == 1280 and
            first[0]['accepted']['height'] == 720 and first[0]['accepted']['fps'] == 30, '初始流不是实际720p30/8000')
    old_sink = initial['observed']['decoder']['sink_instance'] if initial['observed']['decoder'] else None
    old_serial = 1
    revision = 1
    last_stats = baseline['statistics']
    last_identity = None
    for ack, row, budget in zip(acks, rows, (14000, 8000)):
        status = row['status']; h, d = applied(status, budget, revision)
        require(status['session_id'] == client['session_id'] and status['target'] == client['target'], '本地target或授权generation变化')
        identity = (row['authorization_id'], row['surface_id'], row['hwnd'])
        require(all(integer(v, 1) for v in identity) and identity[0] == client['authorization_id'] and
                (last_identity is None or last_identity == identity), '批准/Surface/HWND被重新创建')
        require(row['volume'] == 57 and row['release_all']['accepted_count'] == 1 and
                type(row['window_style']) is int and row['window_style'] & 0x00cf0000 == 0, '缺少保留音量、全屏或ReleaseAll确认')
        snapshot = row['snapshot']; stats = snapshot['statistics']
        require(snapshot['context'] == context and snapshot['route'] == route and snapshot['selected_app'] == app, '上下文、route或应用被替换')
        require(snapshot['phase'] == 'streaming' and stats['frames_presented'] > last_stats['frames_presented'] and
                stats['audio_frames_played'] > last_stats['audio_frames_played'], '新流实际呈现或声音未恢复')
        require(d['sink_instance'] != old_sink and h['session_serial'] > old_serial and h['process_instance'] in instances, '新流复用了旧native owner或旧host serial')
        rid = status['request_id']
        stages = [(i, v) for i, v in commands if v.get('request_id') == rid]
        require([v['kind'] for _, v in stages] == ['arm', 'drain_arm', 'finish'], '原始pipe缺少真实prepare/drain/finish或重复副作用')
        permit = stages[0][1]['permit_id']
        require(stages[0][1]['options'] == status['requested'], 'pipe准备请求与实际请求不同')
        matching_ack = [a for a in [ack] if a.get('schema') == 'oreach.stream-control' and a.get('version') == 2 and
                        a.get('session_id') == client['session_id'] and a.get('generation') == context['generation'] and
                        a.get('wire_media_id') == context['wire_media_id'] and a.get('request_id') == rid and
                        a.get('from_stream_revision') == revision and a.get('to_stream_revision') == status['stream_revision'] and
                        a.get('body') == dict(kind='result_ack', permit_id=permit, status='applied')]
        require(matching_ack, '缺少当前交易在认证控制流收到的原始result_ack')
        for i, value in stages:
            require(value['old_session_serial'] == old_serial and value['from_stream_revision'] == revision and
                    value['to_stream_revision'] == status['stream_revision'] and value['permit_id'] == permit and
                    value['session_id'] == client['session_id'] and value['generation'] == context['generation'] and
                    value['wire_media_id'] == context['wire_media_id'], 'pipe许可跨流错绑')
            response = [v for j, v in replies if j > i and v.get('request_id') == rid and v['kind'] == value['kind']]
            expected = dict(arm='prepared', drain_arm='joined_and_armed', finish='finished')[value['kind']]
            require(len(response) == 1 and response[0]['status'] == expected and response[0]['permit_id'] == permit and response[0]['error'] is None,
                    '缺少成功的本机生命周期回复')
        joined = [e for e in events if e['event'] == 'joined' and e['session_serial'] == old_serial and e['permit_id'] == permit]
        allocated = [e for e in events if e['event'] == 'allocated' and e['session_serial'] == h['session_serial'] and e['permit_id'] == permit]
        configured = [e for e in events if e['event'] == 'configured' and e['session_serial'] == h['session_serial'] and e['permit_id'] == permit and e['observation'] == h]
        require(len(joined) == len(allocated) == 1 and configured and joined[0]['sequence'] < allocated[0]['sequence'] < configured[0]['sequence'],
                '新配置未关联旧join后分配的真实session')
        old_sink, old_serial, revision = d['sink_instance'], h['session_serial'], status['stream_revision']
        last_identity, last_stats = identity, stats
    return {'status': 'passed', 'switches': 2, 'skips': 0, 'source_sha': source_sha,
            'session_id': client['session_id'], 'final_stream_revision': revision}


def verify_sources(client, host, source_sha):
    for report, role in ((client, 'client'), (host, 'host')):
        require(report['status'] == 'role_completed_awaiting_pair_verification' and report['role'] == role and
                report['source_sha'] == source_sha and report['exit_code'] == 0 and report['skips'] == 0, '双端实际runner没有完成同候选执行')
    for key in ('contract_sha', 'runtime_sha', 'ornova_profile_sha', 'producer_sha256', 'binaries'):
        require(client[key] == host[key] and bool(client[key]), '双端产物/运行合同不一致：'+key)
    require(client['contract_sha'] == 'dc900a0e5c7e79733f580f946cfe52a2ec3be6d4', '错误的固定合同')


def unique_object(pairs):
    value = {}
    for key, item in pairs:
        require(key not in value, 'JSON包含重复字段')
        value[key] = item
    return value


def strict_json(raw):
    return json.loads(raw, object_pairs_hook=unique_object)


def read_ack_capture(path, source_sha, run_id, run_attempt):
    """核实已关闭的原始接收 body；envelope 仅用于与业务证据比较。"""
    path = Path(path)
    raw = path.read_bytes()
    seal = strict_json(path.with_suffix('.closed.json').read_bytes())
    require(raw.endswith(b'\n') and raw.strip(), '原始ACK文件截断或为空')
    rows = [strict_json(line) for line in raw.splitlines()]
    header, records = rows[0], rows[1:]
    require(header.get('kind') == 'capture_open' and header.get('schema') == 'oreach.stream-ack-evidence'
            and header.get('version') == 1 and header.get('role') == 'client' and header.get('profile') == 2
            and header.get('raw_encoding') == 'base64-original-json-body'
            and header.get('source_sha') == source_sha and header.get('run_id') == str(run_id)
            and header.get('run_attempt') == str(run_attempt), 'ACK来源/Auth/运行身份不符')
    require(re.fullmatch('[0-9a-f]{32}', header.get('capture_id', ''))
            and path.name == 'ack-' + header['capture_id'] + '.jsonl', '采集文件身份不符')
    require(seal.get('kind') == 'capture_closed' and seal.get('status') == 'complete'
            and seal.get('dropped') == 0 and seal.get('capture') == header
            and seal.get('file') == path.name and 'error' not in seal, 'ACK采集未关闭、溢出或写入失败')
    require(seal.get('summary') == dict(count=len(records), bytes=len(raw), sha256=hashlib.sha256(raw).hexdigest()),
            'ACK文件截断、增补或封存摘要不符')
    require(records, '认证reader没有收到result_ack')
    envelopes = []
    fields = {'schema', 'version', 'session_id', 'generation', 'wire_media_id', 'request_id',
              'from_stream_revision', 'to_stream_revision', 'body'}
    for sequence, record in enumerate(records, 1):
        require(record.get('kind') == 'result_ack' and record.get('sequence') == sequence, 'ACK接收顺序缺失或乱序')
        body = base64.b64decode(record['raw_body_base64'], validate=True)
        require(0 < len(body) <= 65536 and record.get('raw_size') == len(body)
                and record.get('raw_sha256') == hashlib.sha256(body).hexdigest(), 'ACK原始字节长度或摘要不符')
        envelope = strict_json(body)
        require(envelope == record.get('envelope') and set(envelope) == fields
                and envelope['schema'] == 'oreach.stream-control' and envelope['version'] == 2,
                'ACK规范化投影与原始envelope不符')
        require(envelope['session_id'] == header['session_id'] and envelope['generation'] == header['generation']
                and integer(envelope['generation'], 1) and integer(envelope['wire_media_id'], 1), 'ACK不属于本次Auth')
        require(integer(envelope['from_stream_revision'], 1) and integer(envelope['to_stream_revision'], 2)
                and envelope['from_stream_revision'] < envelope['to_stream_revision'], 'ACK流revision无效')
        ack = envelope['body']
        require(set(ack) == {'kind', 'permit_id', 'status'} and ack['kind'] == 'result_ack'
                and ack['status'] in ('applied', 'failed')
                and re.fullmatch('[0-9a-f]{32}', ack['permit_id'])
                and re.fullmatch('[0-9a-f]{32}', envelope['request_id']), '非result_ack或许可身份无效')
        envelopes.append(envelope)
    return envelopes


def verify_directory(client_dir, host_dir, ack_log, source_sha):
    client_dir, host_dir = Path(client_dir), Path(host_dir)
    read = lambda p: json.loads(p.read_text(encoding='utf-8'))
    client_runner, host_runner = read(client_dir/'runner.json'), read(host_dir/'runner.json')
    verify_sources(client_runner, host_runner, source_sha)
    checked = {}
    for root, report, names in ((client_dir, client_runner, ('client-result.json', 'initial-status.json', 'initial-snapshot.json', 'client-status.jsonl')),
                                (host_dir, host_runner, ('host-result.json', 'oreach-stream-events.jsonl', 'oreach-stream-stdout.log'))):
        for name in names:
            digest = hashlib.sha256((root/name).read_bytes()).hexdigest()
            require(report['artifacts'].get(name) == digest, '原始证据与实际runner封存摘要不符：'+name)
            checked[report['role']+'/'+name] = digest
    ack_log = Path(ack_log).resolve()
    relative = ack_log.relative_to(client_dir.resolve()).as_posix()
    require(client_runner.get('ack_log') == relative, 'ACK不是本次runner登记的采集文件')
    for path in (ack_log, ack_log.with_suffix('.closed.json')):
        name = path.relative_to(client_dir.resolve()).as_posix()
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        require(client_runner['artifacts'].get(name) == digest, 'ACK与runner封存摘要不符')
        checked['client/' + name] = digest
    acks = read_ack_capture(ack_log, source_sha, client_runner['run_id'], client_runner['run_attempt'])
    pipe = [json.loads(line) for line in (host_dir / 'oreach-stream-events.jsonl').read_text(encoding='utf-8').splitlines()]
    result = verify_pair(read(client_dir/'client-result.json'), read(host_dir/'host-result.json'),
        read(client_dir/'initial-status.json'), read(client_dir/'initial-snapshot.json'), pipe,
        session_events((host_dir/'oreach-stream-stdout.log').read_text(encoding='utf-8')),
        acks, source_sha)
    result['evidence_sha256'] = checked
    return result
