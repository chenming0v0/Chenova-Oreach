# SPDX-License-Identifier: AGPL-3.0-only
"""只读源码或云端日志；不加载 DLL、不创建窗口、不执行媒体。"""
import argparse
import json
from pathlib import Path
import re

IMPLEMENTATION = 'moonlight-ffmpeg-h264-auto-sample-v1'
MODES = [(1280, 720, fps) for fps in (30, 60, 90, 120, 144)]
MARKER = 'OREACH_DECODER_MODE_PROBE '


def require(text, *tokens):
    for token in tokens:
        assert token in text, f'缺少候选探测合同：{token}'


def verify_sources(root):
    root = Path(root)
    module = root / 'engine/client/windows'
    read = lambda path: (module / path).read_text(encoding='utf-8')
    header = read('native/mode_probe.h')
    probe = read('native/mode_probe.cpp')
    caps = read('native/capabilities.cpp')
    upstream = read('vendor/moonlight-qt/app/streaming/video/ffmpeg.cpp')
    renderer = read('vendor/moonlight-qt/app/streaming/video/ffmpeg-renderers/sdlvid.cpp')
    tuples = [tuple(map(int, row)) for row in re.findall(r'\{(1280),\s*(720),\s*(\d+)\}', header)]
    assert tuples == MODES, tuples
    require(header, IMPLEMENTATION, 'std::array<DecoderModeProbe, decoder_probe_modes.size()>',
            'reason.empty() && modes.front().initialized')
    require(read('CMakeLists.txt'), 'native/mode_probe.cpp')
    require(probe, 'FFmpegVideoDecoder decoder(true)', 'params.width = mode.width', 'params.height = mode.height',
            'params.frameRate = mode.fps', 'params.vds = StreamingPreferences::VDS_AUTO',
            'params.renderer = StreamingPreferences::RS_AUTO', 'params.enableVsync = true; params.enableFramePacing = true',
            'params.testOnly = false', 'decoder.initialize(&params)', 'decoder.isHardwareAccelerated()',
            'decoder.getBackendRenderer()->getRendererName()', 'fps_not_validated_by_test_only',
            'decoder_or_renderer_initialization_failed', 'decoder_probe_exception')
    assert 'VDS_FORCE_SOFTWARE' not in probe and 'getDecoderMaxResolution' not in probe + caps
    require(probe, 'using ProbeWindow = std::unique_ptr<SDL_Window, decltype(&SDL_DestroyWindow)>',
            'if (initialized_) SDL_QuitSubSystem(flags_)', 'if (id) SDL_CloseAudioDevice(id)',
            'using OpusDecoder = std::unique_ptr<OpusMSDecoder', 'av_log_set_level(log_level_)',
            'SDL_ResetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE)', 'SDL_WINDOW_HIDDEN')
    body = probe.split('DecoderProbe probe_decoder_modes()', 1)[1].split('std::wstring decoder_probe_environment()', 1)[0]
    assert body.index('SDL_WasInit(SDL_INIT_VIDEO | SDL_INIT_EVENTS | SDL_INIT_AUDIO)') < body.index('SDL_SetMainReady()')
    assert body.index('SdlSubsystem video') < body.index('ProbeWindow window') < body.index('probe_mode(window.get()') < body.index('probe_audio()')
    assert 'std::async' not in body and 'std::thread' not in body
    require(read('native/media_windows.cpp'), 'std::lock_guard lock(owners_mutex);',
            'output(output_json, capabilities(!owners.empty()))', 'require(owners.empty()')
    require(caps, 'if (active) cache.refresh_after_active = true;\n    else refresh(cache);',
            '!cache.refresh_after_active && cache.checked && environment == cache.environment && now - cache.checked < 5000000',
            'std::async(std::launch::async, probe_decoder_modes).get()',
            'decoder_probe_environment() != environment', 'desktop_output_changed_during_probe',
            'next = DecoderProbe{}', 'cache.probe = std::move(next)', 'capability_probe_exception',
            'quote(decoder_probe_implementation)', 'cached.modes.front().hardware',
            r'\"max_width\":1280,\"max_height\":720,\"max_fps\":30', '"[]"')
    assert 'INT_MAX' not in caps
    assert re.search(r'^    cache\.probe = std::move\(next\);$', caps, re.MULTILINE), '失败必须无条件替换缓存'
    require(probe, 'EnumDisplayDevicesW(nullptr', 'EnumDisplaySettingsExW', 'EDD_GET_DEVICE_INTERFACE_NAME',
            'OpenInputDesktop', 'GetUserObjectInformationW', 'CloseDesktop', 'mode.dmDisplayFrequency',
            'mode.dmDisplayOrientation', 'monitor.DeviceID', 'device.DeviceKey', r'\"fps_configure_accepted\":false')
    # 精确核对上游证据缺口：固定样本与目标 FPS 脱钩，pacer 仅在非 TestFrameOnly 路径创建。
    require(upstream, 'm_StreamFps = params->frameRate;', 'm_Pkt->data = (uint8_t*)k_H264TestFrame;',
            '(m_TestOnly || separateTestDecoder) ? TestMode::TestFrameOnly : TestMode::TestFrame',
            'if (testMode != TestMode::TestFrameOnly) {', 'm_Pacer->initialize(params->window, params->frameRate,')
    pacer_start = upstream.index('if (testMode != TestMode::TestFrameOnly) {')
    assert pacer_start < upstream.index('m_Pacer = new Pacer') < upstream.index('m_DecoderThread = SDL_CreateThread')
    require(read('vendor/moonlight-qt/app/streaming/video/ffmpeg_videosamples.cpp'), '720p 60 FPS H.264')
    require(renderer, 'if (params->testOnly)', 'SDL_CreateRenderer', 'session->flushWindowEvents()')
    # 正式启动仍重新选择并初始化，候选探测没有替换媒体生命周期。
    require(read('native/moonlight_video.cpp'), 'std::make_unique<FFmpegVideoDecoder>(false)',
            'decoder->initialize(&params)', 'bridge_->stop();decoder.reset();bridge_->resetDecoder()')
    shared = (root / 'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/media/shared/WindowsStreamCapabilities.kt').read_text(encoding='utf-8')
    require(shared, IMPLEMENTATION, 'if (!validEnvelope)', 'if (mode != defaultMode)',
            'codec["max_fps"] == JsonPrimitive(30)', 'codec["max_width"] == JsonPrimitive(1280)',
            'codec["max_height"] == JsonPrimitive(720)', 'codec["hdr"] == JsonPrimitive(false)',
            'codec["bit_depths"] == JsonArray(listOf(JsonPrimitive(8)))',
            'testOnly 未验证目标 FPS', 'checkedHostOffer(offer, authorization)',
            'codec.text("implementation") != "moonlight-ffmpeg-h264"')
    assert 'ConfigureAccepted' not in shared
    return {'candidates': tuples, 'implementation': IMPLEMENTATION, 'max_published_fps': 30,
            'fps_configure_evidence': False, 'compiled': False, 'media_executed': False}


def verify_diagnostic(value, require_software=False):
    """检查真实云端日志的证据层级；不会把全候选样本成功升级为高 FPS。"""
    assert value['version'] == 1 and value['implementation'] == IMPLEMENTATION
    assert value['probe_id'] > 0 and value['process_id'] > 0 and value['observed_monotonic_us'] > 0
    assert value['selection'] == value['renderer_selection'] == 'auto'
    assert (value['sample_width'], value['sample_height'], value['sample_fps']) == (1280, 720, 60)
    rows = value['modes']
    assert [(row['width'], row['height'], row['fps']) for row in rows] == MODES
    for row in rows:
        assert row['fps_configure_accepted'] is False
        assert type(row['initialize_accepted']) is bool and type(row['hardware']) is bool
        if row['initialize_accepted']:
            assert row['backend'] and row['reason'] == 'fps_not_validated_by_test_only'
        else:
            assert not row['hardware'] and not row['backend']
            assert row['reason'] in ('not_probed', 'decoder_or_renderer_initialization_failed', 'decoder_probe_exception')
    available = not value['reason'] and rows[0]['initialize_accepted']
    assert value['available'] is available
    assert value['published_max_fps'] == (30 if available else 0)
    if require_software:
        assert available, '云端软件回退正例必须真的可用'
        assert all(row['initialize_accepted'] and not row['hardware'] and row['backend'] == 'SDL' for row in rows)
    return {'probe_id': value['probe_id'], 'available': available,
            'initialized_fps': [row['fps'] for row in rows if row['initialize_accepted']],
            'published_max_fps': value['published_max_fps'], 'fps_configure_evidence': False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[3])
    parser.add_argument('--log', type=Path, help='已有云端日志文件；不会执行生成日志的程序')
    parser.add_argument('--require-software', action='store_true')
    args = parser.parse_args()
    result = {'source': verify_sources(args.root)}
    if args.require_software and not args.log:
        parser.error('--require-software 需要实际云端 --log')
    if args.log:
        records = [json.loads(line.split(MARKER, 1)[1]) for line in args.log.read_text(encoding='utf-8').splitlines() if MARKER in line]
        assert records, '日志缺少候选探测结果'
        result['cloud_diagnostics'] = [verify_diagnostic(value, args.require_software) for value in records]
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
