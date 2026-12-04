# SPDX-License-Identifier: AGPL-3.0-only
"""仅在 GitHub-hosted 交互桌面运行真实 Sunshine 配对、呈现、OS 输入和音频。"""
import argparse
import ctypes as C
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from cloud_audio import install_probe, tone
from archive_io import sha256
from provenance import build_info, checksum_directory
from source_lock import REPO, dump, load_lock
from windows_sunshine import execute
from hosted_desktop.ocr import probe_ocr


def require_json(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def verify_live_evidence(path, output, runtime_files):
    sys.path.insert(0, str(REPO / 'tests/media/windows-client'))
    from live_auto_evidence import provenance, verify_auto_evidence
    evidence = require_json(path)
    identity = {key: os.environ[env] for key, env in
                (('source_sha', 'GITHUB_SHA'), ('run_id', 'GITHUB_RUN_ID'), ('run_attempt', 'GITHUB_RUN_ATTEMPT'))}
    verify_auto_evidence(evidence, output, provenance(REPO, runtime_files, identity))
    if (evidence.get('status') != 'passed' or evidence.get('route') != 'loopback'
            or evidence.get('audio_output_driver') != 'wasapi'):
        raise ValueError('真实原生 loopback、WASAPI 播放或路由标记不符')
    if (evidence.get('source_sha') != os.environ['GITHUB_SHA']
            or evidence.get('run_id') != os.environ['GITHUB_RUN_ID']
            or evidence.get('run_attempt') != os.environ['GITHUB_RUN_ATTEMPT']):
        raise ValueError('真实配对证据与本次 source/run/attempt 不匹配')
    rounds = evidence.get('rounds')
    if not isinstance(rounds, list) or len(rounds) != 2:
        raise ValueError('必须保留两次独立真实连接')
    for expected_number, record in enumerate(rounds, 1):
        observed = record.get('input_observed') or {}
        ocr = ''.join(str(record.get('render_readback_ocr', '')).split()).lower()
        expected_text = str(record.get('input_expected', '')).lower()
        screenshot = output / str(record.get('screenshot', ''))
        if (record.get('round') != expected_number or record.get('duration_seconds', 0) < 30
                or record.get('presented_frames', 0) < 60 or record.get('first_frame_ms', 1e9) > 10000
                or record.get('audio_frames_played', 0) <= 0 or not expected_text
                or expected_text not in str(observed.get('text', '')).lower()
                or observed.get('keys_down') != 0 or observed.get('buttons_down') != 0
                or observed.get('button_clicks', 0) < expected_number or not observed.get('editor_focused')
                or not evidence.get('nonce') or observed.get('nonce') != evidence['nonce']
                or evidence['nonce'].lower() not in ocr
                or expected_text not in ocr or not screenshot.is_file() or screenshot.stat().st_size <= 1000):
            raise ValueError(f'第 {expected_number} 次连接缺少 30 秒画面/音频/OS 输入/OCR/释放原始证据')
    if not evidence.get('second_connection_succeeded') or not evidence.get('cleanup_completed'):
        raise ValueError('第二次连接或退出清理没有完成')
    actual = {name: hashlib.sha256((output / name).read_bytes()).hexdigest()
              for name in evidence.get('artifacts', {})
              if (output / name).is_file()}
    if actual != evidence.get('artifacts'):
        raise ValueError('真实画面读回 BMP 摘要不匹配')
    return evidence


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('clients', 'sunshine', 'harness', 'os-window', 'tooling-manifest', 'preparation', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    if (os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true'
            or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted'
            or os.environ.get('RUNNER_OS') != 'Windows'
            or os.environ.get('RUNNER_ARCH') != 'X64'
            or os.environ.get('GITHUB_REPOSITORY') != 'chenming0v0/Chenova-Oreach'
            or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491'):
        parser.error('只允许真正云端 GitHub-hosted Windows x64 交互 runner')
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    collection_state = output / 'collection-state.json'
    if collection_state.is_file():
        initial = require_json(collection_state)
        if initial.get('status') != 'pending':
            raise ValueError('交互证据目录不是本次运行的 pending 状态')
    preparation = args.preparation.resolve()
    tooling = require_json(args.tooling_manifest.resolve())
    prepared = require_json(preparation / 'preparation.json')
    ocr_lock = require_json(preparation / 'ocr-sources.json')
    identity = [('source_sha', os.environ['GITHUB_SHA']), ('run_id', os.environ['GITHUB_RUN_ID']),
                ('run_attempt', os.environ['GITHUB_RUN_ATTEMPT'])]
    if prepared.get('status') != 'passed' or any(str(prepared.get(k)) != v for k, v in identity):
        parser.error('交互桌面准备证据失败或不属于本次 GitHub run')
    if any(str(tooling.get(k)) != v for k, v in identity):
        parser.error('固定 OCR 工具清单与本次 GitHub run 不匹配')
    if tooling.get('english_model_sha256') != ocr_lock['english_model']['sha256']:
        parser.error('运行时英语 OCR 模型不符合固定来源 SHA256')
    tesseract = Path(tooling['executable']).resolve()
    runner_temp = Path(os.environ['RUNNER_TEMP']).resolve()
    if not tesseract.is_file() or not tesseract.is_relative_to(runner_temp):
        parser.error('OCR 必须由本次 runner 自动准备在 RUNNER_TEMP 内')
    if sha256(tesseract) != tooling.get('executable_sha256'):
        parser.error('本次云端 OCR 可执行文件摘要与准备清单不符')
    tessdata = Path(tooling['tessdata']).resolve()
    english_model = tessdata / 'eng.traineddata'
    if (not tessdata.is_relative_to(runner_temp) or not english_model.is_file()
            or sha256(english_model) != ocr_lock['english_model']['sha256']):
        parser.error('实际使用的英语 OCR 模型路径或摘要不符合本次固定来源')
    runtime_version, _ = probe_ocr(tesseract, tessdata, output)
    if runtime_version != tooling['version']:
        parser.error('云端 OCR 运行版本与准备清单不符')
    audio = require_json(preparation / 'audio' / 'render-endpoints.json')
    if (audio.get('identity', {}).get('git_sha') != os.environ['GITHUB_SHA']
            or audio.get('identity', {}).get('run_id') != os.environ['GITHUB_RUN_ID']):
        parser.error('实际 Render endpoint 证据与本次 GitHub run 不匹配')
    default = [item for item in audio.get('endpoints', [])
               if item.get('IsDefault') is True and item.get('Role') == 'Multimedia']
    if (len(default) != 1 or 'CABLE Input' not in default[0].get('FriendlyName', '')
            or 'VB-Audio' not in default[0].get('FriendlyName', '')):
        parser.error('Windows Multimedia 默认输出没有指向已验签的 VB-CABLE endpoint')

    from hosted_desktop.desktop import desktop_snapshot, window_layout
    desktop = desktop_snapshot()
    layout = window_layout(desktop)
    info = build_info(load_lock(), 'windows-interactive-media')
    info.update(status='running', route='loopback', media_e2e='pending-live-native-evidence',
                desktop=desktop, window_layout=layout, audio_endpoint=default[0],
                tesseract={'version': tooling['version'], 'sha256': tooling['executable_sha256'],
                           'english_model_sha256': tooling['english_model_sha256']})
    dump(collection_state, {'status': 'running', 'source_sha': info['source_sha'],
                            'run_id': info['run_id'], 'run_attempt': info['run_attempt']})
    runtime = args.clients.resolve() / 'native'
    os.environ['PATH'] = str(runtime) + os.pathsep + os.environ['PATH']
    os.environ['CI'] = 'true'
    os.environ['SDL_AUDIODRIVER'] = 'wasapi'
    private = output.parent / (output.name + '-private')
    private.mkdir(exist_ok=False)
    import winsound
    try:
        from cloud_tools import prepare
        prepare(output / 'tooling')
        host_tools = [args.harness.resolve(), args.os_window.resolve()]
        for path in [*host_tools, args.sunshine.resolve() / 'resources/media/sunshine/sunshine.exe']:
            if not path.is_file():
                raise ValueError('缺少真实同 SHA hosted 测试输入：' + str(path))
        info['host_tools'] = {path.name: sha256(path) for path in host_tools}
        for script, extra, result in [
            ('run_lifecycle.py', [], 'host-lifecycle'),
            ('run_exact_modes.py', ['--library', runtime / 'oreach_media_client.dll'], 'host-exact-modes'),
            ('run_protocol_os.py', ['--library', runtime / 'oreach_media_client.dll',
                                    '--window', args.os_window.resolve()], 'host-protocol-os')]:
            try:
                if script == 'run_exact_modes.py':
                    for check in ('test_exact_probe.py', 'test_encoder_selection.py'):
                        execute([sys.executable, '-B', REPO / 'tests/media/windows-host' / check],
                                output / (check.removesuffix('.py') + '.log'))
                if script == 'run_protocol_os.py':
                    execute([sys.executable, '-B', REPO / 'tests/media/windows-host/test_protocol_input.py'],
                            output / 'host-protocol-input-regression.log')
                execute([sys.executable, '-B', REPO / 'tests/media/windows-host' / script,
                         '--harness', args.harness.resolve(), '--install', args.sunshine.resolve(),
                         '--output', private / result, *extra], output / (result + '.log'))
            finally:
                dest = output / result
                dest.mkdir()
                for name in ['lifecycle.json', 'protocol-os.json', 'os-events.json', 'received.h264',
                             'host-observation.json', 'window-current.json', 'exact-modes.json']:
                    source = private / result / name
                    if source.is_file():
                        shutil.copy2(source, dest / name)
            if script == 'run_exact_modes.py':
                sys.path.insert(0, str(REPO / 'tests/media/windows-host'))
                from stream_probe_evidence import check_exact_report
                check_exact_report(require_json(dest / 'exact-modes.json'), dict(identity))
            if script == 'run_protocol_os.py':
                protocol = require_json(dest / 'protocol-os.json')
                if protocol.get('status') != 'passed' or any(str(protocol.get(k)) != v for k, v in identity):
                    raise ValueError('真实OS协议输入证据失败或source/run/attempt不匹配')
        execute([sys.executable, '-B', REPO / 'tests/media/windows-client/test_live_auto.py'],
                output / 'live-auto-regression.log')
        frequency = tone(output / 'source-tone.wav')
        winsound.PlaySound(str(output / 'source-tone.wav'),
                           winsound.SND_FILENAME | winsound.SND_ASYNC | winsound.SND_LOOP)
        sys.path[:0] = [str(REPO / 'tests/media/protocol'), str(REPO / 'tests/media/windows-client')]
        import sunshine_harness
        original_host = sunshine_harness.Sunshine

        class PrivateHost(original_host):
            def start(self):
                previous = os.environ.get('OREACH_PRIVATE_STATE_DIR')
                os.environ['OREACH_PRIVATE_STATE_DIR'] = str(self.directory.resolve())
                try:
                    super().start()
                finally:
                    if previous is None:
                        os.environ.pop('OREACH_PRIVATE_STATE_DIR', None)
                    else:
                        os.environ['OREACH_PRIVATE_STATE_DIR'] = previous

        sunshine_harness.Sunshine = PrivateHost
        opus = list(runtime.glob('*opus*.dll'))
        if len(opus) != 1:
            raise ValueError('固定 Opus 运行库必须唯一')
        records = install_probe(opus[0], output, frequency)
        import run_live_cloud
        from live_auto_evidence import PUBLIC_NAMES
        live = private / 'live'
        sys.argv = ['run_live_cloud.py', '--protocol', str(runtime / 'oreach_media_client.dll'),
                    '--sinks', str(runtime / 'oreach_windows_media.dll'),
                    '--sunshine', str((args.sunshine / 'resources/media/sunshine/sunshine.exe').resolve()),
                    '--input-window', str(runtime / 'input_roundtrip.exe'),
                    '--tesseract', str(tesseract), '--tessdata', str(tessdata), '--output', str(live)]
        try:
            run_live_cloud.main()
        finally:
            for name in PUBLIC_NAMES:
                path = live / name
                if path.is_file():
                    shutil.copy2(path, output / name)
        live_evidence = verify_live_evidence(output / 'live-evidence.json', output,
            {'oreach_media_client.dll': runtime / 'oreach_media_client.dll',
             'oreach_windows_media.dll': runtime / 'oreach_windows_media.dll',
             'sunshine.exe': args.sunshine / 'resources/media/sunshine/sunshine.exe',
             'input_roundtrip.exe': runtime / 'input_roundtrip.exe'})
        if len(records) != 2 or len(live_evidence['rounds']) != 2:
            raise ValueError('两轮连接必须都生成真实 SDL 音频消费证据')
        info.update(status='passed', media_e2e='windows-native-loopback-passed',
                    audio='verified-default-render-loopback-and-two-sdl-consumers',
                    pairing='two-real-sunshine-pairing-rounds', input='os-feedback-and-release-verified')
    except Exception as error:
        info.update(status='failed', error=str(error))
        raise
    finally:
        winsound.PlaySound(None, 0)
        dump(collection_state, {'status': info['status'], 'source_sha': info['source_sha'],
                                'run_id': info['run_id'], 'run_attempt': info['run_attempt'],
                                'error': info.get('error')})
        dump(output / 'BUILD-INFO.json', info)
        checksum_directory(output)


if __name__ == '__main__':
    main()
