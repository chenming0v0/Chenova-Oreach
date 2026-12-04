# SPDX-License-Identifier: AGPL-3.0-only
"""完整 live 的原始 sink 回调采集和纯文件验收，不加载原生库。"""
import ctypes as C
import hashlib
import json
import re
import threading
import time

SCHEMA = 'windows-live-auto-v1'
TRACE_NAMES = ('live-auto-1.jsonl', 'live-auto-2.jsonl')
ARTIFACT_NAMES = ('live-1.bmp', 'live-2.bmp', *TRACE_NAMES,
                  'desktop-layout.json', 'host-observation.json')
PUBLIC_NAMES = ('live-evidence.json', *ARTIFACT_NAMES)
SOURCE_PATHS = (
    'tests/media/windows-client/live_sinks.py',
    'tests/media/windows-client/run_live_cloud.py',
    'tests/media/windows-client/live_auto_evidence.py',
    'tests/media/windows-client/live_geometry.py',
    'tests/media/windows-client/input_roundtrip.cpp',
    'scripts/media/hosted_desktop/desktop.py',
    'engine/client/windows/compat/streaming/streamutils.h',
    'tests/media/protocol/native_client.py',
    'tests/media/protocol/sunshine_harness.py',
    'scripts/media/cloud_interactive.py', 'scripts/media/cloud_audio.py',
    'engine/ffi/src/assembly/windows.rs', 'engine/client/windows/src/sink.rs',
    'engine/client/windows/native/common.h', 'engine/client/windows/native/media_windows.cpp',
    'engine/client/windows/native/moonlight_bridge.cpp',
    'engine/client/windows/native/moonlight_video.cpp',
    'engine/client/windows/native/moonlight_observer.cpp',
    'engine/client/windows/native/audio_opus.cpp',
    'engine/media-client/native/callbacks.c', 'engine/media-client/native/client_bridge.c',
    'engine/native/include/oreach_media_v1.h',
)
RUNTIME_NAMES = ('oreach_media_client.dll', 'oreach_windows_media.dll',
                 'sunshine.exe', 'input_roundtrip.exe')
STREAM = {'width': 1280, 'height': 720, 'fps': 30, 'codec': 'h264',
          'bit_depth': 8, 'hdr': False, 'audio': 'stereo'}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fingerprint(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def provenance(root, runtime_files, identity):
    require(set(runtime_files) == set(RUNTIME_NAMES), '缺少实际运行二进制来源')
    return dict(identity, schema=SCHEMA,
                lock_sha256=digest(root / 'third_party/media/upstreams.lock.json'),
                sources={name: digest(root / name) for name in SOURCE_PATHS},
                binaries={name: digest(path) for name, path in runtime_files.items()})


def context_value(context):
    return {name: int(getattr(context, name)) for name in
            ('abi_version', 'struct_size', 'media_id', 'wire_media_id', 'generation')}


class Collector:
    def __init__(self, binding):
        self.binding = binding
        self.lock = threading.RLock()
        self.records = []
        self.presented, self.decoded, self.errors = [], [], []
        self.first_ns, self.played, self.idr_pending = None, 0, False
        self.statistics = {}

    def mark(self, record_type, **fields):
        with self.lock:
            record = dict(seq=len(self.records) + 1, observed_monotonic_ns=time.monotonic_ns(),
                          binding_id=self.binding['binding_id'], type=record_type, **fields)
            self.records.append(record)
            return record

    def event(self, event):
        # 原始数据复制、序号分配和观察时间必须同锁；不在锁内调用 native。
        with self.lock:
            payload = C.string_at(event.payload.data, event.payload.len).decode('utf-8') if event.payload.len else ''
            record = self.mark('callback', context=context_value(event.context), kind=int(event.kind),
                               abi_version=int(event.abi_version), struct_size=int(event.struct_size),
                               status=int(event.status), frame_index=int(event.frame_index),
                               pts_us=int(event.pts_us), monotonic_us=int(event.monotonic_us),
                               value=int(event.value), payload=payload)
            if event.kind == 5:
                self.decoded.append((int(event.frame_index), int(event.pts_us)))
            elif event.kind == 6:
                if self.first_ns is None:
                    self.first_ns = record['observed_monotonic_ns']
                self.presented.append((int(event.frame_index), int(event.pts_us)))
            elif event.kind == 7:
                self.played = int(event.value)
            elif event.kind == 8:
                self.statistics = json.loads(payload)
            elif event.kind == 9:
                self.errors.append(payload)
            elif event.kind == 11:
                self.idr_pending = True

    def save(self, path):
        with self.lock:
            text = ''.join(json.dumps(row, ensure_ascii=False) + '\n' for row in self.records)
        path.write_text(text, encoding='utf-8', newline='\n')


def round_summary(collector, trace_name):
    with collector.lock:
        rows = list(collector.records)
        start, close = only(rows, 'client_start'), only(rows, 'client_close')
        stats = [(row, json.loads(row['payload'])) for row in rows
                 if row['type'] == 'callback' and row['kind'] == 8]
        require(stats and collector.first_ns is not None, '缺少首帧或原始统计，详见本轮trace')
        final_row, final = stats[-1]
        return dict(binding=dict(collector.binding), auto_trace=trace_name,
                    presented_frames=len(collector.presented), decoded_frames=len(collector.decoded),
                    first_frame_ms=(collector.first_ns - start['observed_monotonic_ns']) / 1e6,
                    duration_seconds=(close['observed_monotonic_ns'] - start['observed_monotonic_ns']) / 1e9,
                    audio_frames_played=collector.played, decoder_name=final.get('decoder_name'),
                    decoder_names=list(dict.fromkeys(value.get('decoder_name') for _, value in stats)),
                    final_statistics=final, final_statistics_seq=final_row['seq'], gpu_validation='not-established')


def require(ok, message):
    if not ok:
        raise ValueError(message)


def integer(value, minimum=0):
    return type(value) is int and minimum <= value <= (1 << 64) - 1


def only(rows, kind):
    matches = [row for row in rows if row['type'] == kind]
    require(len(matches) == 1, '缺少或重复生命周期记录：' + kind)
    return matches[0]


def verify_round(rows, record, expected_provenance):
    require(bool(rows), '缺少 AUTO 原始回调')
    binding = only(rows, 'created')['binding']
    require(binding == record.get('binding'), '轮次摘要与实际 create 绑定不符')
    require(binding['round'] == record['round'] and binding['provenance_sha256'] == fingerprint(expected_provenance),
            'AUTO 轮次或源摘要不符')
    require(all(integer(binding[key], 1) for key in ('process_id', 'sink_handle', 'client_handle', 'hwnd')),
            '缺少实际进程/句柄绑定')
    require(isinstance(binding['binding_id'], str) and bool(binding['binding_id']), '缺少轮次身份')
    context = binding['context']
    require(context == {'abi_version': 1, 'struct_size': 32, 'media_id': 9,
                        'wire_media_id': 7, 'generation': 2}, '与真实协议夹具 context 不符')
    require(binding['session_id'] == 'protocol-harness', '协议 session 来源不符')
    previous = 0
    for seq, row in enumerate(rows, 1):
        require(row['seq'] == seq and row['binding_id'] == binding['binding_id'], '乱序/跨轮原始记录')
        stamp = row['observed_monotonic_ns']
        require(integer(stamp, 1) and stamp >= previous, '观察时间不是锁下单调顺序')
        previous = stamp
    created, options = only(rows, 'created'), only(rows, 'options')
    require(created['rc'] == 0 and options['rc'] == 0 and created['seq'] < options['seq'], 'create/options 未成功')
    require(options['arguments'] == {'sink_handle': binding['sink_handle'], 'hardware': 1,
                                     'muted': 0, 'native_input': 0, 'input_callback': None, 'userdata': None},
            '完整 live 必须实际调用 AUTO/native_input=false/stereo')
    volumes = [row for row in rows if row['type'] == 'volume']
    require(len(volumes) == 2, '缺少初始静音及显式恢复音量调用')
    for row, percent in zip(volumes, (0, 100)):
        require(row['rc'] == 0 and row['arguments'] == {'media_id': context['media_id'],
                'generation': context['generation'], 'percent': percent}, '实际音量参数不符')
    configured = only(rows, 'configured')
    require(configured['context'] == dict(media_id=9, wire_media_id=7, generation=2, session_id='protocol-harness')
            and all(configured['options'].get(k) == v for k, v in STREAM.items()), '真实流必须为 H264 720p30 stereo')
    paired = only(rows, 'paired')
    require(paired['attempt'] == ('windows-live-first' if record['round'] == 1 else 'windows-live-restore'),
            '缺少本轮实际配对/恢复调用')
    start, started = only(rows, 'client_start'), only(rows, 'client_started')
    closing, closed = only(rows, 'client_close'), only(rows, 'client_closed')
    held, released = only(rows, 'input_held'), only(rows, 'input_released')
    destroyed, window = only(rows, 'destroyed'), only(rows, 'window_closed')
    quiet = only(rows, 'quiescent')
    require(quiet is rows[-1] and quiet['observed_monotonic_ns'] - window['observed_monotonic_ns'] >= 100_000_000,
            '缺少释放后的静止观察窗口')
    require(options['seq'] < volumes[0]['seq'] < configured['seq'] < paired['seq'] < start['seq'] < started['seq'],
            'options/静音/配置/配对/启动顺序不符')
    require(started['rc'] == 0 and start['client_handle'] == binding['client_handle'], '实际启动句柄不符')
    require(started['seq'] < volumes[1]['seq'] < held['seq'] < closing['seq'] < closed['seq']
            < released['seq'] < destroyed['seq'] < window['seq'], '播放或清理顺序不符')
    require(closing['client_handle'] == binding['client_handle'] and closed['client_handle_after'] == 0,
            '协议 stop/cleanup/destroy 未返回成功')
    require(destroyed['sink_handle'] == binding['sink_handle'] and destroyed['rc'] == 0
            and window['thread_joined'] is True and window['hwnd_alive'] is False, 'sink/窗口未完整释放')
    require(held['observation']['keys_down'] > 0 and released['observation']['keys_down'] == 0
            and released['observation']['buttons_down'] == 0, '缺少按住 Shift 断开后的 OS 释放证据')
    require(released['observation'] == record['input_observed'], '释放观察与轮次摘要不同')
    callbacks = [row for row in rows if row['type'] == 'callback']
    require(callbacks and not any(row['type'].endswith('_failed') for row in rows), '回调缺失或生命周期失败')
    decoded, presented, stats, audio = {}, {}, [], []
    for row in callbacks:
        require(row['context'] == context and row['abi_version'] == 1 and row['struct_size'] == 104,
                '回调 ABI/context 来源不符')
        require(start['seq'] < row['seq'] < closed['seq'] and row['status'] == 0 and row['kind'] not in (9, 10),
                '错误事件或回收后迟到回调')
        require(all(integer(row[k]) for k in ('frame_index', 'pts_us', 'monotonic_us', 'value')), '64位回调数据无效')
        if row['kind'] in (5, 6):
            frames = decoded if row['kind'] == 5 else presented
            index, pts = row['frame_index'], row['pts_us']
            require(index not in frames, '重复 decoded/presented 帧号')
            if row['kind'] == 6:
                require(index in decoded and decoded[index]['pts_us'] == pts and row['monotonic_us'] > 0,
                        'presented 缺少同轮同64位 index/PTS 的 decoded')
            frames[index] = row
        elif row['kind'] == 7:
            require(volumes[1]['seq'] < row['seq'] and row['value'] > 0, '静音期间出现播放或空音频事件')
            audio.append(row)
        elif row['kind'] == 8:
            value = json.loads(row['payload'])
            require(re.fullmatch(r'moonlight-h264(?:_[a-z0-9]+)?-(?:software|hardware)', value.get('decoder_name', '')),
                    '缺少实际 AVCodecContext decoder 名称')
            require(all(integer(value.get(k)) for k in ('frames_received', 'frames_decoded', 'frames_presented',
                                                        'video_packets_dropped', 'audio_frames_played')),
                    '原始统计计数不完整')
            stats.append((row, value))
    require(len(presented) >= 60 and stats and audio, '不足60真实呈现或缺少统计/音频回调')
    require(any(row['seq'] < closing['seq'] and value['frames_decoded'] > 0 and value['frames_presented'] > 0
                for row, value in stats), '缺少播放期间与帧关联的实际decoder统计')
    final_row, final = stats[-1]
    require(closing['seq'] < final_row['seq'] < closed['seq']
            and max(row['seq'] for row in [*decoded.values(), *presented.values()]) < final_row['seq'],
            '缺少 stop/join 后最后统计')
    require(final['frames_decoded'] == len(decoded) and final['frames_presented'] == len(presented)
            and final['frames_received'] >= len(decoded) >= len(presented)
            and final['frames_received'] == len(presented) + final['video_packets_dropped'],
            '最终统计与实际 decoded/presented/回收计数不一致')
    require(final['audio_frames_played'] > 0 and final.get('audio_source') == 'sdl_device_callback',
            '最终统计缺少 SDL 实际消费')
    last = list(presented.values())[-1]
    require(final.get('last_presented_pts_us') == last['pts_us']
            and integer(final.get('last_presented_monotonic_us'), 1), '最终统计丢失最后呈现身份')
    first = next(iter(presented.values()))
    first_ms = (first['observed_monotonic_ns'] - start['observed_monotonic_ns']) / 1e6
    duration = (closing['observed_monotonic_ns'] - start['observed_monotonic_ns']) / 1e9
    require(0 <= first_ms <= 10000 and duration >= 30, '首帧10秒/播放30秒原始时间门槛失败')
    names = list(dict.fromkeys(value['decoder_name'] for _, value in stats))
    expected = dict(presented_frames=len(presented), decoded_frames=len(decoded), first_frame_ms=first_ms,
                    duration_seconds=duration, audio_frames_played=audio[-1]['value'], decoder_name=final['decoder_name'],
                    decoder_names=names, final_statistics=final, final_statistics_seq=final_row['seq'])
    require(all(record.get(k) == v for k, v in expected.items()), '轮次摘要与原始回调/最终统计不同')
    require(record.get('gpu_validation') == 'not-established', 'decoder 名称不能替代 GPU adapter/性能验收')
    return binding, window['observed_monotonic_ns'], created['observed_monotonic_ns']


def verify_auto_evidence(evidence, output, expected_provenance):
    require(evidence.get('auto_schema') == SCHEMA and evidence.get('provenance') == expected_provenance,
            '旧夹具或 AUTO 来源/hash 不匹配')
    require(all(evidence.get(key) == expected_provenance[key] for key in
                ('source_sha', 'run_id', 'run_attempt', 'lock_sha256')), '完整 live 与 AUTO 来源不一致')
    require(set(evidence.get('artifacts', {})) == set(ARTIFACT_NAMES), '完整 live 产物白名单不完整或有额外项')
    for name in ARTIFACT_NAMES:
        require((output / name).is_file() and digest(output / name) == evidence['artifacts'][name],
                '原始产物缺失或 hash 改变：' + name)
    rounds = evidence.get('rounds', [])
    require(len(rounds) == 2, 'AUTO 必须有两轮独立连接')
    bindings, previous_end = [], 0
    for number, record in enumerate(rounds, 1):
        require(record['round'] == number and record.get('auto_trace') == TRACE_NAMES[number - 1]
                and record.get('screenshot') == f'live-{number}.bmp', '跨轮或非白名单证据路径')
        rows = [json.loads(line) for line in (output / record['auto_trace']).read_text(encoding='utf-8').splitlines()]
        binding, end, start = verify_round(rows, record, expected_provenance)
        require(start > previous_end, '上一轮未释放即开始下一轮')
        bindings.append(binding)
        previous_end = end
    require(bindings[0]['process_id'] == bindings[1]['process_id']
            and all(bindings[0][key] != bindings[1][key] for key in ('binding_id', 'sink_handle', 'client_handle')),
            '两轮复用了旧 sink/client 身份')
    cleanup = evidence.get('process_cleanup', {})
    require(not evidence.get('cleanup_errors') and cleanup.get('sunshine_exited') is True
            and cleanup.get('sunshine_reader_joined') is True and cleanup.get('input_process_exited') is True
            and cleanup.get('input_window_alive') is False
            and all(integer(cleanup.get(key), 1) for key in ('sunshine_pid', 'input_pid')),
            'Sunshine/输入进程或窗口没有完成退出')
