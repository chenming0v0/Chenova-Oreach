# SPDX-License-Identifier: AGPL-3.0-only
"""只读源码或云端日志；不加载 DLL、不创建窗口、不执行媒体。"""
import argparse
import json
from pathlib import Path
import re

SAMPLE_IMPLEMENTATION = 'moonlight-ffmpeg-h264-auto-sample-v1'
IMPLEMENTATION = 'moonlight-ffmpeg-h264-auto-config-v2'
SAMPLE_SOURCE = 'moonlight-qt-a85f933ed0bcdefd47e70719a3b8d2f98b840897:k_H264TestFrame'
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
    session = read('native/mode_probe_session.cpp')
    bridge = read('native/moonlight_bridge.cpp')
    upstream = read('vendor/moonlight-qt/app/streaming/video/ffmpeg.cpp')
    renderer = read('vendor/moonlight-qt/app/streaming/video/ffmpeg-renderers/sdlvid.cpp')
    tuples = [tuple(map(int, row)) for row in re.findall(r'\{(1280),\s*(720),\s*(\d+)\}', header)]
    assert tuples == MODES, tuples
    require(header, IMPLEMENTATION, 'std::array<DecoderModeProbe, decoder_probe_modes.size()>',
            'initialized && pull_ready && cleanup_completed && reason.empty()')
    require(read('CMakeLists.txt'), 'native/mode_probe.cpp', 'native/mode_probe_session.cpp')
    require(session, 'std::make_unique<FFmpegVideoDecoder>(false)', 'params.width = mode.width', 'params.height = mode.height',
            'params.frameRate = mode.fps', 'params.vds = StreamingPreferences::VDS_AUTO',
            'params.renderer = StreamingPreferences::RS_AUTO', 'params.enableVsync = true; params.enableFramePacing = true',
            'params.testOnly = false', 'session.decoder->initialize(&params)', 'session.decoder->isHardwareAccelerated()',
            'session.decoder->getBackendRenderer()->getRendererName()', 'session.bridge.waitForIdlePull(',
            'result.cleanup_completed = MoonlightBridge::active() == nullptr',
            'decoder_or_renderer_initialization_failed', 'decoder_probe_exception', 'decoder_pull_not_ready',
            'probe_renderer_error', 'table.on_event = event')
    assert session.index('MoonlightBridge bridge') < session.index('std::unique_ptr<FFmpegVideoDecoder> decoder')
    cleanup = session.split('~ProbeSession()', 1)[1].split('bool failed()', 1)[0]
    assert cleanup.index('bridge.stop()') < cleanup.index('decoder.reset()') < cleanup.index('bridge.resetDecoder()')
    require(bridge, 'waiting_for_frame_=!stopped_ && !interrupt_ && !pending_',
            'wake_.wait(lock,[&]{return stopped_ || interrupt_ || pending_;})',
            'wake_.wait_for(lock,timeout', 'waiting_for_frame_ && !stopped_ && !interrupt_ && !pending_')
    assert 'VDS_FORCE_SOFTWARE' not in session and 'getDecoderMaxResolution' not in probe + caps + session
    assert 'submitDecodeUnit(' not in session and '.submit(' not in session
    require(probe, 'row.mode.width != modes.front().mode.width', 'row.mode.height != modes.front().mode.height',
            'row.mode.fps != expected.fps || !row.configured()) break;', 'if (!reason.empty()) return 0;',
            'if (!row.hardware) return false;', 'if (MoonlightBridge::active())', 'moonlight_bridge_in_use')
    require(probe, 'using ProbeWindow = std::unique_ptr<SDL_Window, decltype(&SDL_DestroyWindow)>',
            'if (initialized_) SDL_QuitSubSystem(flags_)', 'if (id) SDL_CloseAudioDevice(id)',
            'using OpusDecoder = std::unique_ptr<OpusMSDecoder', 'av_log_set_level(log_level_)',
            'SDL_ResetHint(SDL_HINT_RENDER_DIRECT3D_THREADSAFE)', 'SDL_WINDOW_HIDDEN')
    body = probe.split('DecoderProbe probe_decoder_modes(int width, int height)', 1)[1].split('std::wstring decoder_probe_environment()', 1)[0]
    assert body.index('SDL_WasInit(SDL_INIT_VIDEO | SDL_INIT_EVENTS | SDL_INIT_AUDIO)') < body.index('SDL_SetMainReady()')
    assert body.index('SdlSubsystem video') < body.index('ProbeWindow window') < body.index('configure_decoder_mode(window.get()') < body.index('probe_audio()')
    assert 'std::async' not in body and 'std::thread' not in body
    require(read('native/media_windows.cpp'), 'std::lock_guard lock(owners_mutex);',
            'output(output_json, capabilities(!owners.empty()))', 'require(owners.empty()')
    require(caps, 'if (active) cache.refresh_after_active = true;\n    else refresh(cache, width, height);',
            '!cache.refresh_after_active && cache.checked && environment == cache.environment && now - cache.checked < 5000000',
            'std::async(std::launch::async, probe_decoder_modes, width, height).get()',
            'decoder_probe_environment() != environment', 'desktop_output_changed_during_probe',
            'next = DecoderProbe{}', 'cache.probe = std::move(next)', 'capability_probe_exception',
            'quote(implementation)', 'probe.hardware()', 'std::to_string(probe.max_fps())', '"[]"')
    assert 'INT_MAX' not in caps
    assert re.search(r'^    cache\.probe = std::move\(next\);$', caps, re.MULTILINE), '失败必须无条件替换缓存'
    require(probe, 'EnumDisplayDevicesW(nullptr', 'EnumDisplaySettingsExW', 'EDD_GET_DEVICE_INTERFACE_NAME',
            'OpenInputDesktop', 'GetUserObjectInformationW', 'CloseDesktop', 'mode.dmDisplayFrequency',
            'mode.dmDisplayOrientation', 'monitor.DeviceID', 'device.DeviceKey', 'row.configured()', r'\"throughput_measured\":false', 'Pacer::initialize')
    # 固定样本保持60FPS；正式非TestFrameOnly路径把候选FPS交给真实Pacer。
    require(upstream, 'm_StreamFps = params->frameRate;', 'm_Pkt->data = (uint8_t*)k_H264TestFrame;',
            '(m_TestOnly || separateTestDecoder) ? TestMode::TestFrameOnly : TestMode::TestFrame',
            'if (testMode != TestMode::TestFrameOnly) {', 'm_Pacer->initialize(params->window, params->frameRate,')
    pacer_start = upstream.index('if (testMode != TestMode::TestFrameOnly) {')
    assert pacer_start < upstream.index('m_Pacer = new Pacer') < upstream.index('m_DecoderThread = SDL_CreateThread')
    require(read('vendor/moonlight-qt/app/streaming/video/ffmpeg_videosamples.cpp'), '720p 60 FPS H.264')
    pacer = read('vendor/moonlight-qt/app/streaming/video/ffmpeg-renderers/pacer/pacer.cpp')
    require(pacer, 'm_MaxVideoFps = maxVideoFps;', 'm_VsyncRenderer->prepareToRender();',
            'm_Stopping = true;', 'SDL_WaitThread(m_VsyncThread, nullptr);',
            'SDL_WaitThread(m_RenderThread, nullptr);')
    for name in ('LiWaitForNextVideoFrame', 'LiPollNextVideoFrame', 'LiCompleteVideoFrame', 'LiWakeWaitForVideoFrame'):
        assert re.search(r'#define\s+' + name + r'\s+oreach_ml_', read('compat/Limelight.h'))
    require(upstream, 'SDL_AtomicSet(&m_DecoderThreadShouldQuit, 1);', 'LiWakeWaitForVideoFrame();',
            'SDL_WaitThread(m_DecoderThread, NULL);', 'delete m_Pacer;', 'avcodec_free_context(&m_VideoDecoderCtx);')
    require(renderer, 'if (params->testOnly)', 'SDL_CreateRenderer', 'session->flushWindowEvents()')
    # 正式启动仍重新选择并初始化，候选探测没有替换媒体生命周期。
    require(read('native/moonlight_video.cpp'), 'std::make_unique<FFmpegVideoDecoder>(false)',
            'decoder->initialize(&params)', 'bridge_->stop();decoder.reset();bridge_->resetDecoder()')
    shared = (root / 'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/media/shared/WindowsStreamCapabilities.kt').read_text(encoding='utf-8')
    require(shared, IMPLEMENTATION, SAMPLE_IMPLEMENTATION, 'if (!validEnvelope)', 'if (mode != defaultMode)',
            'codec["max_fps"] == JsonPrimitive(30)', 'codec["max_width"] == JsonPrimitive(1280)',
            'codec["max_height"] == JsonPrimitive(720)', 'codec["hdr"] == JsonPrimitive(false)',
            'codec["bit_depths"] == JsonArray(listOf(JsonPrimitive(8)))',
            'testOnly 未验证目标 FPS', 'checkedHostOffer(offer, authorization)',
            'codec.text("implementation") != "moonlight-ffmpeg-h264"')
    require(shared, 'StreamModeEvidenceLevel.ConfigureAccepted', 'clientReason == null',
            'maximum in configuredFrameRates', 'mode.fps > requireNotNull(maximum)',
            'legacyCodecs.size != 1', 'setOf(30, 60, 90, 120, 144)')
    tests = root / 'tests/media/windows-client'
    require((tests / 'CMakeLists.txt').read_text(encoding='utf-8'), 'add_subdirectory(mode_probe)')
    require((tests / 'mode_probe/CMakeLists.txt').read_text(encoding='utf-8'),
            'get_target_property(PROBE_SOURCES oreach_windows_media SOURCES)',
            'add_executable(mode_probe_validation', 'add_dependencies(mode_probe_validation oreach_windows_media)')
    require((tests / 'mode_probe/cloud_main.cpp').read_text(encoding='utf-8'),
            'bridge_lifecycle(); renderer_failure(); projection_cases(); capabilities_lifecycle();',
            'oreach_media_windows_sinks_capabilities_v1', 'oreach_windows_sinks_options_v1(owner_, 1, 1, 0',
            'oreach-invalid-probe-driver', 'mask < 32', 'probe_count() == 3', 'L"hei1491"')
    require((tests / 'mode_probe/run_cloud.py').read_text(encoding='utf-8'),
            "os.environ.get('COMPUTERNAME', '').lower() == 'hei1491'", 'timeout=180',
            'check=True', 'verify_bundle', 'verify_runtime', 'verify_log', "'binary_sha256'", "'log_sha256'",
            "status='failed'", 'subprocess.TimeoutExpired')
    require((tests / 'mode_probe/evidence.py').read_text(encoding='utf-8'),
            'verify_diagnostic', 'IDENTITY_FIELDS', 'producer_build_info_sha256', 'producer_file_manifest_sha256',
            'windows_media_sources_sha256', 'verify_summary', 'runtime_sha256')
    return {'candidates': tuples, 'implementation': IMPLEMENTATION, 'max_candidate_fps': 144,
            'fps_configure_seam': True, 'compiled': False, 'media_executed': False}


def verify_sample_diagnostic(value, require_software=False):
    """检查真实云端日志的证据层级；不会把全候选样本成功升级为高 FPS。"""
    assert value['version'] == 1 and value['implementation'] == SAMPLE_IMPLEMENTATION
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


def verify_diagnostic(value, require_software=False):
    """仅验证版本化诊断合同；日志本身的真实性仍由同源云端执行/产物来源保证。"""
    if value['implementation'] == SAMPLE_IMPLEMENTATION:
        return verify_sample_diagnostic(value, require_software)
    assert value['version'] == 2 and value['implementation'] == IMPLEMENTATION
    assert value['probe_id'] > 0 and value['process_id'] > 0 and value['observed_monotonic_us'] > 0
    assert value['selection'] == value['renderer_selection'] == 'auto'
    assert (value['sample_width'], value['sample_height'], value['sample_fps']) == (1280, 720, 60)
    assert value['sample_source'] == SAMPLE_SOURCE and value['fps_consumer'] == 'Pacer::initialize'
    assert value['throughput_measured'] is False
    rows = value['modes']
    assert [(row['width'], row['height'], row['fps']) for row in rows] == MODES
    prefix = 0
    continuous = True
    for row in rows:
        assert row['codec'] == 'h264' and row['bit_depth'] == 8 and row['hdr'] is False
        for field in ('initialize_accepted', 'pull_ready', 'cleanup_completed', 'fps_configure_accepted', 'hardware'):
            assert type(row[field]) is bool
        configured = row['initialize_accepted'] and row['pull_ready'] and row['cleanup_completed'] and not row['reason']
        assert row['fps_configure_accepted'] is configured
        if row['initialize_accepted']:
            assert row['backend']
            assert row['reason'] in ('', 'decoder_pull_not_ready', 'probe_renderer_error')
        else:
            assert not row['pull_ready'] and not row['hardware'] and not row['backend']
            assert row['reason'] in ('not_probed', 'decoder_or_renderer_initialization_failed', 'decoder_probe_exception')
        if row['reason'] == 'decoder_pull_not_ready':
            assert not row['pull_ready']
        continuous = continuous and configured
        if continuous:
            prefix = row['fps']
    if value['reason']:
        prefix = 0
    assert value['available'] is (prefix != 0)
    assert value['published_max_fps'] == prefix
    if require_software:
        assert prefix == 144, '云端软件回退正例必须完成全部候选配置'
        assert all(row['fps_configure_accepted'] and not row['hardware'] and row['backend'] == 'SDL' for row in rows)
    return {'probe_id': value['probe_id'], 'available': bool(prefix),
            'configured_fps': [row['fps'] for row in rows if row['fps_configure_accepted']],
            'published_max_fps': prefix, 'fps_configure_evidence': bool(prefix), 'throughput_measured': False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[3])
    parser.add_argument('--log', type=Path, help='已有云端日志文件；不会执行生成日志的程序')
    parser.add_argument('--require-software', action='store_true')
    parser.add_argument('--require-config', action='store_true', help='拒绝将旧样本版本当作本轮配置证据')
    args = parser.parse_args()
    result = {'source': verify_sources(args.root)}
    if (args.require_software or args.require_config) and not args.log:
        parser.error('--require-software/--require-config 需要实际云端 --log')
    if args.log:
        records = [json.loads(line.split(MARKER, 1)[1]) for line in args.log.read_text(encoding='utf-8').splitlines() if MARKER in line]
        assert records, '日志缺少候选探测结果'
        if args.require_config:
            assert all(value['implementation'] == IMPLEMENTATION for value in records), '配置证据必须来自auto-config-v2'
        result['cloud_diagnostics'] = [verify_diagnostic(value, args.require_software) for value in records]
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
