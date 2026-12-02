# SPDX-License-Identifier: AGPL-3.0-only
"""把同次 Windows 受控 host 的真实 HostPrepared 固化成 Android 端可校验的合同。

只读云端已产出的 lifecycle/protocol-os 证据，不启动任何进程，不代替实时媒体。
"""
import argparse
import json
import os
from pathlib import Path

SCHEMA = 1
KIND = 'windows-host-contract-v1'
CHANNELS = (('http', 0), ('https', -5), ('rtsp', 21), ('video', 9), ('control', 10), ('audio', 11))
INPUT_REQUIRED = ('relative_mouse', 'absolute_mouse', 'mouse_buttons', 'scroll', 'raw_keyboard', 'text', 'drag')
INPUT_FORBIDDEN = ('touch', 'tap', 'global_back', 'global_home', 'requires_accessibility')
AUDIO_MODES = {'muted', 'stereo', 'surround51', 'surround71'}
# 两次 prepare 使用不同私有状态目录，证书必然不同；其余对外合同必须逐项一致。
STABLE_OFFER_FIELDS = ('schema_version', 'media_id', 'session_id', 'generation', 'role', 'protocol',
                       'base_port', 'app', 'display', 'codecs', 'input', 'audio')


class ContractError(ValueError):
    pass


def require(condition, detail):
    if not condition:
        raise ContractError(detail)


def load_json(path):
    return json.loads(Path(path).read_text(encoding='utf-8-sig'))


def lifecycle_prepared(document):
    require(document.get('status') == 'passed', 'Windows lifecycle 证据未通过')
    cases = document.get('cases')
    require(isinstance(cases, list), 'Windows lifecycle 缺少用例列表')
    for case in cases:
        if case.get('name') == 'unicode_ready':
            prepared = case.get('prepared')
            require(isinstance(prepared, dict) and 'offer' in prepared and 'endpoint' in prepared,
                    'lifecycle 未记录真实 HostPrepared')
            return prepared
    raise ContractError('lifecycle 缺少 unicode_ready 用例')


def validate(prepared):
    endpoint, offer, context = prepared['endpoint'], prepared['offer'], prepared['context']
    base = endpoint.get('base_port')
    require(endpoint.get('address') == '127.0.0.1', 'Windows host 端点必须是 loopback')
    require(isinstance(base, int) and 6 <= base <= 65514, 'base_port 越界')
    ports = endpoint.get('ports')
    require(isinstance(ports, dict), '端点缺少六通道端口')
    for name, offset in CHANNELS:
        require(ports.get(name) == base + offset, f'六通道端口 {name} 未使用同一 base')
    require(offer.get('schema_version') == 1, 'offer schema_version 必须为 1')
    require(offer.get('role') == 'host', 'offer 角色必须为 host')
    require(offer.get('protocol') == 'gamestream', 'offer 协议必须为 gamestream')
    require(offer.get('base_port') == base, 'offer base_port 与端点不一致')
    require(offer.get('media_id') == context.get('wire_media_id'), 'offer media_id 与 context 不一致')
    require(offer.get('session_id') == context.get('session_id'), 'offer session_id 与 context 不一致')
    require(offer.get('generation') == context.get('generation'), 'offer generation 与 context 不一致')
    fingerprint = offer.get('server_certificate_sha256')
    require(isinstance(fingerprint, str) and len(fingerprint) == 64 and
            all(ch in '0123456789abcdef' for ch in fingerprint), 'host 证书指纹必须为 64 位小写 hex')
    app = offer.get('app')
    require(isinstance(app, dict) and isinstance(app.get('app_name'), str) and app['app_name'], 'offer 应用名为空')
    require(app.get('app_id') is None or isinstance(app.get('app_id'), int), 'offer app_id 类型无效')
    display = offer.get('display')
    require(isinstance(display, dict) and isinstance(display.get('display_id'), str) and display['display_id'],
            'offer 缺少真实显示输出名')
    require(isinstance(display.get('width'), int) and isinstance(display.get('height'), int) and
            1 <= display['width'] <= 32767 and 1 <= display['height'] <= 32767, 'offer 显示尺寸无效')
    codecs = offer.get('codecs')
    require(isinstance(codecs, list) and codecs, 'offer 没有 codec 能力')
    h264 = [cap for cap in codecs if cap.get('codec') == 'h264']
    require(h264, 'Windows host 未发布 H.264 能力')
    usable = [cap for cap in h264 if 8 in cap.get('bit_depths', []) and cap.get('max_width', 0) >= 1280 and
              cap.get('max_height', 0) >= 720 and cap.get('max_fps', 0) >= 30]
    require(usable, 'H.264 8-bit 能力不足以承载 1280x720@30')
    require(all(isinstance(cap.get('implementation'), str) and cap['implementation'] for cap in usable),
            'codec 缺少实际实现名')
    require(all(not cap.get('hdr') for cap in h264 if 8 in cap.get('bit_depths', [])),
            '8-bit H.264 不能声明 HDR')
    inputs = offer.get('input')
    require(isinstance(inputs, dict), 'offer 缺少输入能力')
    for name in INPUT_REQUIRED:
        require(inputs.get(name) is True, f'Windows host 未开放 {name}')
    for name in INPUT_FORBIDDEN:
        require(inputs.get(name) is False, f'Windows host 的 {name} 必须为 false')
    audio = offer.get('audio')
    require(isinstance(audio, dict), 'offer 缺少音频能力')
    modes = audio.get('modes')
    require(isinstance(modes, list) and modes and set(modes) <= AUDIO_MODES, '音频模式无效')
    require(isinstance(audio.get('sample_rates'), list), '音频采样率列表无效')


def stable_view(prepared):
    offer = prepared['offer']
    return {name: offer.get(name) for name in STABLE_OFFER_FIELDS}


def collect(lifecycle, protocol_os=None, identity=None, base=None):
    prepared = lifecycle_prepared(lifecycle)
    validate(prepared)
    if base is not None:
        require(prepared['endpoint']['base_port'] == base, 'lifecycle 端点与期望 base 不一致')
    if protocol_os is not None:
        other = protocol_os.get('prepared')
        require(isinstance(other, dict) and 'offer' in other, 'protocol-os 未记录真实 HostPrepared')
        require(stable_view(prepared) == stable_view(other),
                '同一 host 的 lifecycle 与 protocol-os 对外合同不一致')
        require(prepared['endpoint']['ports'] == other['endpoint'].get('ports'),
                '同一 host 的六通道端口不一致')
    document = {
        'schema_version': SCHEMA,
        'kind': KIND,
        'offer': prepared['offer'],
        'endpoint': prepared['endpoint'],
        'context': prepared['context'],
        'checks': {
            'protocol': 'gamestream',
            'six_channels': 'same_base',
            'codec': 'h264-8bit-720p30',
            'input': list(INPUT_REQUIRED),
            'audio_modes': prepared['offer']['audio']['modes'],
            'cross_checked_with_protocol_os': protocol_os is not None,
        },
    }
    if identity:
        document.update(identity)
    return document


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--lifecycle', required=True, type=Path)
    parser.add_argument('--protocol-os', type=Path)
    parser.add_argument('--base', type=int)
    parser.add_argument('--producer-sha', required=True)
    parser.add_argument('--producer-run', required=True)
    parser.add_argument('--producer-attempt', required=True)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    require(len(args.producer_sha) == 40 and all(ch in '0123456789abcdef' for ch in args.producer_sha),
            'producer SHA 无效')
    document = collect(
        load_json(args.lifecycle),
        load_json(args.protocol_os) if args.protocol_os else None,
        {
            'producer_sha': args.producer_sha,
            'producer_run': str(args.producer_run),
            'producer_attempt': str(args.producer_attempt),
            'consumer_sha': os.environ.get('GITHUB_SHA', ''),
            'consumer_run': os.environ.get('GITHUB_RUN_ID', ''),
            'consumer_attempt': os.environ.get('GITHUB_RUN_ATTEMPT', ''),
        },
        args.base,
    )
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(document, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


if __name__ == '__main__':
    main()
