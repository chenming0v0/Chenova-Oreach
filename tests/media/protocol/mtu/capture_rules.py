# SPDX-License-Identifier: AGPL-3.0-only
"""只解析真实抓包字段和观测映射；不创建socket或生成媒体数据。"""
import ipaddress
import json
import re
from source_patch import digest

FIELDS = ['frame.cap_len', 'frame.len', 'ip.src', 'ipv6.src', 'ip.dst', 'ipv6.dst',
          'udp.srcport', 'udp.dstport', 'udp.length', 'udp.payload']
DIRECTIONS = {'host_to_client', 'client_to_host'}
CHANNELS = {'video': 3, 'control': 4, 'audio': 5}
LAYERS = {'upstream_udp', 'oreach_v1', 'oreach_v2', 'outer_quic'}
REQUIRED = {'video_host_to_client', 'video_client_to_host', 'audio_data_host_to_client',
            'audio_fec_host_to_client', 'audio_client_to_host',
            'control_host_to_client', 'control_client_to_host'}


def bind_source(source, identity, reference_sha256):
    if not re.fullmatch('[0-9a-f]{40}', identity['source_sha']):
        raise ValueError('缺少完整生产source SHA')
    if any(not re.fullmatch('[1-9][0-9]*', str(identity[k])) for k in ('run_id', 'run_attempt')):
        raise ValueError('缺少实际run/attempt')
    if source.get('passed') is not True or source.get('kind') != 'verified-production-packet-source':
        raise ValueError('缺少通过的生产源码门禁')
    if any(source.get(k) != v for k, v in identity.items()):
        raise ValueError('源码门禁与抓包source/run/attempt不一致')
    if source.get('reference_sha256') != reference_sha256:
        raise ValueError('源码证明不是当前审定包长来源')


def endpoint(value):
    port = value['port']
    if type(port) is not int or not 1 <= port <= 65535:
        raise ValueError('端点端口无效')
    return str(ipaddress.ip_address(value['address'])), port


def load_mapping(path, identity, pcap_sha256):
    mapping = json.loads(path.read_bytes())
    if mapping.get('schema') != 1 or mapping.get('kind') != 'observed-media-endpoint-map':
        raise ValueError('缺少真实端点观测映射')
    if any(mapping.get(k) != v for k, v in identity.items()) or mapping.get('pcap_sha256') != pcap_sha256:
        raise ValueError('映射与捕获的source/run/attempt/pcap不一致')
    trace = mapping['endpoint_log']
    raw = (path.parent / trace['path']).read_bytes()
    if digest(raw) != trace['sha256']:
        raise ValueError('端点原日志hash不匹配')
    lines = raw.decode('utf-8').splitlines()
    flows = {}
    used = set()
    for item in mapping['flows']:
        line = item['line']
        if type(line) is not int or not 1 <= line <= len(lines) or line in used:
            raise ValueError('端点日志行缺失或重复')
        used.add(line)
        observed = json.loads(lines[line - 1])
        if observed.get('kind') != 'observed-media-endpoint' or any(observed.get(k) != v for k, v in identity.items()):
            raise ValueError('端点日志没有同次运行的实际来源')
        flow = observed['flow']
        if item['flow'] != flow:
            raise ValueError('映射与实际端点日志内容不一致')
        if flow['layer'] not in LAYERS or flow['direction'] not in DIRECTIONS:
            raise ValueError('层或方向无效')
        if flow['layer'] == 'outer_quic':
            if flow.get('channel') is not None:
                raise ValueError('外层加密QUIC不能推断媒体通道')
        elif flow['channel'] not in CHANNELS:
            raise ValueError('媒体通道无效')
        if flow['layer'] in {'oreach_v1', 'oreach_v2'}:
            if type(flow.get('wire_media_id')) is not int or not 1 <= flow['wire_media_id'] < 2**64:
                raise ValueError('封套缺少实际wire ID')
            if flow['layer'] == 'oreach_v2' and (type(flow.get('revision')) is not int or not 1 <= flow['revision'] < 2**64):
                raise ValueError('v2封套缺少实际代次')
        key = endpoint(flow['src']) + endpoint(flow['dst'])
        if key in flows:
            raise ValueError('同一端点映射不唯一')
        flows[key] = flow
    if not flows:
        raise ValueError('端点映射为空')
    return flows


def payload_bound(flow, body):
    layer, direction = flow['layer'], flow['direction']
    if layer == 'outer_quic':
        return 'outer_quic_' + direction, len(body), 1452
    if layer in {'oreach_v1', 'oreach_v2'}:
        version = 1 if layer == 'oreach_v1' else 2
        header = 10 if version == 1 else 18
        if len(body) < header or body[0] != version or body[1] != CHANNELS[flow['channel']]:
            raise ValueError('封套版本/通道/长度与观测层不一致')
        if int.from_bytes(body[2:10], 'big') != flow['wire_media_id']:
            raise ValueError('封套wire ID不匹配')
        if version == 2 and int.from_bytes(body[10:18], 'big') != flow['revision']:
            raise ValueError('封套流代次不匹配')
        body = body[header:]
    channel = flow['channel']
    if channel == 'control':
        return 'control_' + direction, len(body), 900
    if direction == 'client_to_host':
        if len(body) not in (4, 20) or (len(body) == 4 and body != b'PING'):
            raise ValueError('反向视频/音频未产生4字节PING或20字节SS_PING')
        return channel + '_' + direction, len(body), 20
    if channel == 'video':
        return 'video_' + direction, len(body), 1040
    if len(body) < 12 or body[0] >> 6 != 2 or body[1] & 127 not in (97, 127):
        raise ValueError('host音频不是预期RTP数据/FEC')
    fec = body[1] & 127 == 127
    return ('audio_fec_' if fec else 'audio_data_') + direction, len(body), 1320 if fec else 1308


def check_rows(text, flows, require_audio_peak=False):
    channels, counts = {}, {key: 0 for key in flows}
    for line in text.splitlines():
        parts = line.split('\t')
        if len(parts) != len(FIELDS):
            raise ValueError('缺失UDP字段或抓包格式不支持')
        cap, wire, src4, src6, dst4, dst6, src, dst, udp, payload = parts
        if bool(src4) == bool(src6) or bool(dst4) == bool(dst6) or not udp:
            raise ValueError('缺少完整IP/UDP来源，不能静默跳过')
        key = (str(ipaddress.ip_address(src4 or src6)), int(src),
               str(ipaddress.ip_address(dst4 or dst6)), int(dst))
        if key not in flows:
            raise ValueError('UDP缺少真实方向/层映射: ' + str(key))
        body = bytes.fromhex(payload.replace(':', ''))
        if int(cap) != int(wire) or len(body) != int(udp) - 8:
            raise ValueError('抓包截断或不是完整UDP包')
        flow = flows[key]
        name, length, maximum = payload_bound(flow, body)
        if length > maximum:
            raise ValueError(f'{name}: captured_udp={length} > bound={maximum}')
        counts[key] += 1
        item = channels.setdefault(name, {'packets': 0, 'max_upstream_payload': 0, 'bound': maximum, 'layers': {}})
        item['packets'] += 1
        item['max_upstream_payload'] = max(item['max_upstream_payload'], length)
        layer = item['layers'].setdefault(flow['layer'], {'packets': 0, 'max_observed_payload': 0})
        layer['packets'] += 1
        layer['max_observed_payload'] = max(layer['max_observed_payload'], len(body))
    missing = REQUIRED - channels.keys()
    if missing or not counts or any(v == 0 for v in counts.values()):
        raise ValueError('缺少实际通道/方向/映射包: ' + str(sorted(missing)))
    if require_audio_peak and channels['audio_fec_host_to_client']['max_upstream_payload'] != 1320:
        raise ValueError('没有观察到要求的实际1320音频FEC极值')
    return channels
