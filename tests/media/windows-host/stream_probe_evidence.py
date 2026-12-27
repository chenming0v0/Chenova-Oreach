# SPDX-License-Identifier: AGPL-3.0-only
"""纯文件/内存证据检查，可被云端 harness 复用；不启动任何媒体进程。"""
import json
import re

RATES = (30, 60, 90, 120, 144)
HARDWARE = {'h264_nvenc [nvenc]', 'h264_qsv [quicksync]', 'h264_amf [amdvce]', 'h264_mf [mediafoundation]'}
IDENTITY = {'output', 'adapter', 'encoder', 'backend'}
TUPLE = {'width', 'height', 'fps', 'bit_depth', 'hdr'}
STAGES = {'display', 'identity', 'device', 'configure', 'convert', 'idr', 'deadline', 'configuration'}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def mode(value):
    require(all(type(value[k]) is int and 1 <= value[k] <= 8192 for k in ('width', 'height')) and
            value['bit_depth'] == 8 and value['hdr'] is False, 'tuple mismatch')
    require(type(value['fps']) is int and value['fps'] in RATES, 'unknown FPS')
    return value['width'], value['height'], value['fps']


def envelope(tuples, size=(1280, 720)):
    maximum = 0
    for fps in RATES:
        if not tuples.get((*size, fps), {}).get('accepted'):
            break
        maximum = fps
    return maximum


class ProbeReplay:
    """与 Rust 独立实现的合同回放；输入样本必须标明模拟或真实来源。"""
    def __init__(self):
        self.retired = False
        self.integration = False
        self.round = 0
        self.pending = self.table = self.stream = None
        self.revision = 0
        self.stream_pending = None
        self.failure = None

    def invalidate(self, reason):
        self.pending = self.table = self.stream = self.stream_pending = None
        self.failure = reason

    def retire(self, reason):
        self.invalidate(reason)
        self.retired = True

    def feed(self, line, stdout=True):
        if self.retired or not stdout:
            return
        if line in ('OREACH_HOST_INTEGRATION_V2', 'OREACH_HOST_INTEGRATION_V3'):
            self.integration = True
            return
        if not self.integration:
            return
        kind = next((k for k in ('PROBE', 'CONFIG') if line.startswith(f'OREACH_STREAM_{k}_V1 ')), None)
        if not kind:
            return
        try:
            value = json.loads(line.split(' ', 1)[1])
            current = value['round']
            require(type(current) is int and current > 0, 'invalid round')
            if current < self.round:
                return
            if kind == 'PROBE':
                self.probe(value)
            else:
                self.config(value)
        except (ValueError, KeyError, TypeError) as error:
            if 'current' in locals() and type(current) is int:
                self.round = max(self.round, current)
            self.invalidate(str(error))

    def probe(self, v):
        current, event = v['round'], v['event']
        if event == 'begin':
            require(set(v) == {'event', 'round', 'output', 'count'}, 'begin fields')
            require(current > self.round and 5 <= v['count'] <= 325 and v['count'] % 5 == 0 and re.fullmatch(r'\\\\\.\\DISPLAY[0-9]{1,10}', v['output']), 'invalid begin')
            self.round = current
            self.table = self.stream = self.stream_pending = self.failure = None
            self.pending = {'round': current, 'output': v['output'], 'tuples': {}, 'identity': None, 'count': v['count']}
            return
        require(self.pending is not None and self.pending['round'] == current, 'missing begin')
        p = self.pending
        if event == 'tuple':
            require(set(v) == {'event', 'round', 'accepted', 'stage', 'bitrate_bps'} | IDENTITY | TUPLE, 'tuple fields')
            fps = mode(v)
            require(fps not in p['tuples'] and v['output'] == p['output'], 'duplicate/output')
            require(type(v['accepted']) is bool and type(v['bitrate_bps']) is int and v['bitrate_bps'] >= 0 and v['stage'] in STAGES, 'stage')
            require(not v['accepted'] or (v['stage'] == 'idr' and v['bitrate_bps'] > 0), 'no IDR proof')
            require(all(re.fullmatch(r'[A-Za-z0-9_.-]{1,64}', v[k]) for k in ('encoder', 'backend')), 'encoder')
            identity = tuple(v[k] for k in ('adapter', 'encoder', 'backend'))
            require((not v['accepted'] and not v['adapter']) or re.fullmatch(r'-?\d+:\d+', v['adapter']), 'adapter')
            if p['identity']:
                require(identity[1:] == p['identity'][1:] and (not identity[0] or identity[0] == p['identity'][0]), 'identity changed')
            elif v['adapter']:
                p['identity'] = identity
            p['tuples'][fps] = v
        elif event == 'end':
            require(set(v) == {'event', 'round', 'count', 'complete', 'baseline'} | IDENTITY, 'end fields')
            require(v['complete'] is True and v['baseline'] is True and v['count'] == p['count'] == len(p['tuples']), 'failed end')
            sizes = {(w, h) for w, h, _ in p['tuples']}
            require(len(p['tuples']) == len(sizes) * len(RATES) and any(envelope(p['tuples'], size) for size in sizes), 'incomplete/baseline')
            require(v['output'] == p['output'] and tuple(v[k] for k in ('adapter', 'encoder', 'backend')) == p['identity'], 'final identity')
            self.table, self.pending = p, None
        else:
            raise ValueError('unknown event')

    def config(self, v):
        require(v['round'] == self.round and type(v['revision']) is int and v['revision'] > 0, 'stream identity')
        revision = v['revision']
        if revision < self.revision:
            return
        if v['event'] == 'begin':
            require(set(v) == {'event', 'round', 'revision'} and revision > self.revision and self.table, 'stream begin')
            self.revision = self.stream_pending = revision
            self.stream = None
        elif v['event'] == 'configured':
            require(set(v) == {'event', 'round', 'revision', 'fps_num', 'fps_den', 'bitrate_bps', 'stage'} | IDENTITY | TUPLE, 'stream fields')
            fps = mode(v)
            require(self.stream_pending == revision and self.table and self.table['tuples'][fps]['accepted'], 'stale/unprobed stream')
            require(v['output'] == self.table['output'] and tuple(v[k] for k in ('adapter', 'encoder', 'backend')) == self.table['identity'], 'stream backend')
            require(v['stage'] == 'session_created' and v['fps_den'] > 0 and v['fps_num'] == v['fps'] * v['fps_den'] and v['bitrate_bps'] > 0, 'actual config')
            self.stream, self.stream_pending = v, None
        else:
            raise ValueError('stream failure')


def check_snapshot(snapshot):
    """读取本次 host diagnostics，而非客户端请求或旧日志中的 Found。"""
    diagnostics = snapshot['diagnostics']
    require(type(diagnostics['pid']) is int and diagnostics['pid'] > 0, 'missing process')
    evidence = diagnostics['stream_modes']
    require(not evidence['pending'] and not evidence['failure'], 'probe unavailable')
    table = evidence['table']
    require(table is not None and table['round'] == evidence['round'] and table['round'] > 0, 'round mismatch')
    require(table['level'] == 'configure_and_idr' and table['tuples'], 'probe level/count')
    tuples = {}
    for item in table['tuples']:
        key = mode(item)
        require(key not in tuples and type(item['accepted']) is bool, 'duplicate/malformed result')
        require(not item['accepted'] or (item['stage'] == 'idr' and item['bitrate_bps'] > 0), 'no IDR proof')
        tuples[key] = item
    sizes = {(w, h) for w, h, _ in tuples}
    require(len(tuples) == len(sizes) * len(RATES), 'incomplete modes')
    maxima = {size: envelope(tuples, size) for size in sizes if envelope(tuples, size)}
    require(maxima and table['max_fps'] == max(maxima.values()), 'hole bridged')
    caps = snapshot['prepared']['offer']['codecs']
    require({(c['max_width'], c['max_height']): c['max_fps'] for c in caps} == maxima, 'v1 envelope mismatch')
    for cap in caps:
        require(cap['codec'] == 'h264' and cap['bit_depths'] == [8] and cap['hdr'] is False, 'codec mismatch')
        require(cap['implementation'] == table['implementation'], 'backend mismatch')
        require(cap['hardware'] == (table['implementation'] in HARDWARE), 'hardware unknown/false mapping')
    return table


def check_stream(snapshot, fps, budget_kbps, minimum_round):
    table = check_snapshot(snapshot)
    stream = snapshot['diagnostics']['stream_modes']['stream']
    require(stream is not None and table['round'] > minimum_round and stream['round'] == table['round'], 'launch did not re-probe')
    require(mode(stream) == (1280, 720, fps) and stream['stage'] == 'session_created' and stream['revision'] > 0, 'missing actual session')
    require(stream['output'] == table['output'] and stream['adapter'] == table['adapter'] and
            f"{stream['encoder']} [{stream['backend']}]" == table['implementation'], 'stream identity mismatch')
    require(stream['fps_num'] == fps * stream['fps_den'] and stream['fps_den'] > 0, 'actual FPS mismatch')
    # 固定协议默认 FEC=20%、双声道低质量每声道96kbps，再扣包开销；CBR_WITH_VBR 可少1bit/s。
    # 预算达到15Mbps时固定Moonlight改请求高质量双声道，Sunshine按每声道256kbps扣除。
    target = budget_kbps * 80 // 100
    target -= min(512 if budget_kbps >= 15000 else 192, target // 5)
    target -= min(500, target // 10)
    require(stream['bitrate_bps'] in (target * 1000, target * 1000 - 1), 'actual encoder bitrate mismatch')
    return stream


def check_exact_report(report, identity):
    """八个真实场景及同来源均必需；配置拒绝不计为该模式成功运行。"""
    require(report.get('status') == 'passed' and report.get('scope') == 'configure_and_idr_not_throughput'
            and report.get('skips') == 0 and not report.get('cleanup_error'), 'exact run incomplete')
    require(all(str(report.get(k)) == str(v) for k, v in identity.items()), 'exact source mismatch')
    expected = [(30, budget) for budget in (8000, 2000, 14000, 20000)] + [(fps, 8000) for fps in RATES[1:]]
    cases = report.get('cases', [])
    require([(c.get('fps'), c.get('budget_kbps')) for c in cases] == expected, 'exact cases incomplete')
    for case in cases:
        require(case.get('status') == 'passed', 'exact case failed')
        if case.get('result') == 'explicitly_rejected':
            require(case['fps'] > case['probe']['max_fps'] and case['error']['code'] == 'unsupported', 'invalid rejection')
        else:
            require(case.get('result') == 'session_configured_and_access_unit', 'missing encoded access unit')
            require(case.get('pid') == case['observed']['diagnostics']['pid'], 'exact process changed')
            actual = check_stream(case['observed'], case['fps'], case['budget_kbps'], case['probe']['round'])
            require(case.get('actual') == actual, 'exact adopted values differ')
    return cases
