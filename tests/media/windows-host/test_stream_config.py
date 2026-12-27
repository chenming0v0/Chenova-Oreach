# SPDX-License-Identifier: AGPL-3.0-only
"""Windows 启动配置的源码/来源合同检查；不执行 Kotlin、Rust 或媒体。"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[3]
SHARED = 'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/media/shared/'
DOMAIN = 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/domain/'


def source(path):
    return (ROOT / path).read_text(encoding='utf-8')


def section(text, start, end):
    return text.split(start, 1)[1].split(end, 1)[0]


class StreamConfigurationSourceTests(unittest.TestCase):
    def assert_order(self, text, *parts):
        cursor = 0
        for part in parts:
            position = text.find(part, cursor)
            self.assertGreaterEqual(position, 0, part)
            cursor = position + len(part)

    def test_freeze_precedes_first_suspend_and_application_owns_failure(self):
        text = source(SHARED + 'WindowsMediaPlatformPort.kt')
        start = section(text, 'override suspend fun start(', 'private suspend fun startOwned(')
        self.assert_order(start, 'authorization.role == MediaRole.Client',
                          'streamConfiguration.begin(authorization)', 'withContext(dispatcher)',
                          'Owner(authorization, stream)', 'owner = current', 'handedOff = true',
                          'applicationScope.async(dispatcher)', 'startOwned(current)',
                          'current.stream?.failed(error)', 'current.starting.await()')
        self.assertIn('if (!handedOff) { stream?.failed(error); stream?.closed() }', start)
        self.assertEqual(text.count('StreamConfigurationOwner()'), 1)
        self.assertIn('streamConfigurationPort: StreamConfigurationPort get() = currentStream.port', text)
        self.assertIn('WindowsCurrentStreamConfiguration(streamConfiguration, backend, enabled = true, onDisplayChanged = ::updateDisplay)', text)

    def test_real_options_use_frozen_preference_and_common_json_serializer(self):
        helper = source(SHARED + 'WindowsStreamConfiguration.kt')
        self.assert_order(helper, 'WindowsStreamCapabilities.read(', 'StreamConfigurationPolicy.resolve(attempt.preference, display, capability)', 'owner.capabilities(attempt.key, capability, display)',
                          'StreamConfigurationPolicy.validateForStart(resolved, capability)',
                          'clientOptions(resolved, audioEnabled)')
        self.assertNotIn('nextPreference', helper)
        mapping = source(SHARED + 'SharedMediaBackend.kt')
        self.assertIn('StreamConfigurationPolicy.options(preference, audioEnabled)', mapping)
        policy = source(DOMAIN + 'StreamConfigurationPolicy.kt')
        self.assertIn('return buildJsonObject', policy)
        for key, value in [('width', 'value.width'), ('height', 'value.height'), ('fps', 'value.fps'),
                           ('bitrate_kbps', 'value.bitrateKbps'), ('codec', '"h264"'),
                           ('bit_depth', '8'), ('hdr', 'false'), ('packet_size', '1024')]:
            self.assertIn(f'put("{key}", {value})', policy)
        self.assertIn('put("audio", if (audioEnabled) "stereo" else "muted")', policy)
        self.assertIn('"超清" to 14000', policy)
        self.assertIn('"原画" to 30000', policy)
        self.assertIn('maxBitrateKbps = 500000', policy)
        self.assertNotIn('coerceIn', helper + mapping)

    def test_fresh_local_caps_audio_and_single_authorized_start_remain_connected(self):
        text = source(SHARED + 'WindowsMediaPlatformPort.kt')
        start = section(text, 'private suspend fun startOwned(', 'private fun checkRunning(')
        self.assertEqual(start.count('backend.takeover(auth)'), 1)
        self.assertEqual(start.count('backend.start(id, options, surfaceId)'), 1)
        self.assert_order(start, 'backend.takeover(auth)', 'surface.ready()', 'backend.authorization(id)',
                          'backend.offer()', 'checkRunning(current)',
                          'localCapabilities()', 'checkRunning(current)',
                          'clientAudio["playback"] == JsonPrimitive(true)',
                          'stereoSupported(requireNotNull(offer), auth)',
                          'current.stream).options(requireNotNull(offer), auth, local, current.audioEnabled)',
                          'backend.start(id, options, surfaceId)')

    def test_whole_record_match_and_unknown_decoder_mode_rejection(self):
        text = source(SHARED + 'WindowsStreamCapabilities.kt')
        predicate = text.split('codecs.firstOrNull { codec ->', 1)[1]
        for expression in ['codec["codec"] == JsonPrimitive("h264")',
                           'codec.getValue("bit_depths").jsonArray.contains(JsonPrimitive(8))',
                           'mode.width <= codec.getValue("max_width").jsonPrimitive.int',
                           'mode.height <= codec.getValue("max_height").jsonPrimitive.int',
                           'mode.fps <= codec.getValue("max_fps").jsonPrimitive.int']:
            self.assertIn(expression, predicate)
        self.assertNotRegex(text, r'maxOf|maxBy|\.max\(')
        self.assertIn('checkedHostOffer(offer, authorization)', text)
        self.assertIn('defaultMode = StreamMode(1280, 720, 30)', text)
        self.assertIn('mode != defaultMode', text)
        self.assertIn('codec.text("implementation") != "moonlight-ffmpeg-h264"', text)
        self.assertIn('moonlight-ffmpeg-h264-auto-sample-v1', text)
        self.assertIn('if (!validEnvelope)', text)
        self.assertIn('testOnly 未验证目标 FPS', text)
        self.assertIn('client["compiled"] != JsonPrimitive(true)', text)
        self.assertIn('client["available"] != JsonPrimitive(true)', text)
        self.assertEqual(text.count('StreamModeEvidenceLevel.LegacyOfferEnvelope'), 2)
        self.assertIn('moonlight-ffmpeg-h264-auto-config-v2', text)
        self.assertIn('clientReason == null && clientCodec?.text("implementation") in setOf(configProbeImplementation, displayProbeImplementation)', text)
        self.assertIn('StreamModeEvidenceLevel.ConfigureAccepted else StreamModeEvidenceLevel.LegacyOfferEnvelope', text)
        self.assertIn('maximum in configuredFrameRates', text)
        self.assertIn('mode.fps > requireNotNull(maximum)', text)
        self.assertIn('legacyCodecs.size != 1', text)
        self.assertNotIn('DeviceDeclared', text)
        self.assertNotIn('getValue("hardware")', text)
        self.assertIn('flatMap(StreamConfigurationPolicy::modesFor)', text)

    def test_accepted_and_presented_never_create_confirmation_or_reopen_stopped_attempt(self):
        text = source(SHARED + 'WindowsMediaPlatformPort.kt')
        self.assert_order(text, 'backend.start(id, options, surfaceId)', 'acceptedTarget(accepted, auth)',
                          'current.target = target', 'if (!current.stopping) current.stream?.submitted(target)')
        present = section(text, 'suspend fun present(', 'suspend fun showSurface(')
        self.assert_order(present, 'current.authorization != value.authorization || current.target != value.target',
                          'if (owner !== current)', 'if (!current.stopping)',
                          'else if (value.canPresent) {', 'current.stream?.streaming(requireNotNull(value.target))')
        release = section(text, 'override suspend fun release(', 'private suspend fun stopNative(')
        self.assert_order(release, 'interrupt(authorization)', 'current.starting.join()',
                          'current.surface!!.close() else stopNative(current)', 'current.stream?.closed()', 'owner = null')
        helper = source(SHARED + 'WindowsStreamConfiguration.kt')
        for method in ('submitted', 'streaming', 'failed', 'closed'):
            self.assertIn(f'owner.{method}(attempt.key', helper)
        self.assertNotIn('state.attempt', helper)
        self.assertNotIn('ConfirmedStream(', helper + text)
        self.assertNotIn('ObservedStreamValue(', helper + text)

    def test_current_change_uses_public_unsupported_path_without_media_stop(self):
        owner = source(DOMAIN + 'StreamConfigurationOwner.kt')
        current = section(owner, 'override suspend fun changeCurrent(', 'fun begin(')
        self.assertIn('StreamChangeResult.Unsupported', current)
        self.assertIn('attempt?.target != target', current)
        for forbidden in ('stop(', 'start(', 'takeover(', 'release(', 'saveNextStart('):
            self.assertNotIn(forbidden, current)
        store = source(DOMAIN + 'StreamConfigurationStore.kt')
        self.assertIn('it.changeCurrent(target, value)', store)
        self.assertNotIn('stop(', store)

    def test_auto_uses_existing_upstream_hardware_then_software_with_muted_input_contract(self):
        assembly = source('engine/ffi/src/assembly/windows.rs')
        self.assertRegex(assembly, r'WindowsSinkOptions\s*\{\s*prefer_d3d11va: true,\s*native_input: false,\s*initial_audio_volume: 0,')
        sink = source('engine/client/windows/src/sink.rs')
        self.assertIn('u32::from(self.options.prefer_d3d11va)', sink)
        video = source('engine/client/windows/native/moonlight_video.cpp')
        self.assertIn('params.vds=hardware_?StreamingPreferences::VDS_AUTO:StreamingPreferences::VDS_FORCE_SOFTWARE', video)
        self.assertIn('params.enableVsync=true;params.enableFramePacing=true', video)
        decoder = source('engine/client/windows/vendor/moonlight-qt/app/streaming/video/ffmpeg.cpp')
        self.assert_order(decoder, 'if (params->vds != StreamingPreferences::VDS_FORCE_SOFTWARE)',
                          'tryInitializeHwAccelDecoder(params, 0,',
                          'if (params->vds != StreamingPreferences::VDS_FORCE_HARDWARE)',
                          'tryInitializeRendererForUnknownDecoder(decoder, params, false)')

    def test_native_sources_bind_host_probe_and_keep_client_default_envelope(self):
        host = source('engine/host/windows/src/lib.rs')
        for value in ('max_width,', 'max_height,', 'max_fps,', 'bit_depths: vec![8]', 'hdr: false'):
            self.assertIn(value, host)
        modes = source('engine/host/windows/src/stream_modes.rs')
        self.assertIn('.take_while(|rate| self.tuples[&(width, height, *rate)].accepted)', modes)
        self.assertIn('encoder.modes.push((width, height, maximum))', modes)
        self.assertIn('modes: Vec::new()', source('engine/host/windows/src/encoder.rs'))
        self.assertNotIn('max_stream_resolution = 1280x720', source('engine/host/windows/src/config.rs'))
        native = source('engine/client/windows/native/capabilities.cpp')
        probe = source('engine/client/windows/native/mode_probe.cpp')
        header = source('engine/client/windows/native/mode_probe.h')
        session = source('engine/client/windows/native/mode_probe_session.cpp')
        self.assertIn('probe_decoder_modes', native)
        self.assertIn('VDS_AUTO', session)
        self.assert_order(session, 'MoonlightBridge bridge', 'std::make_unique<FFmpegVideoDecoder>(false)',
                          'bridge.stop()', 'decoder.reset()', 'bridge.resetDecoder()')
        self.assertIn('session.bridge.waitForIdlePull(', session)
        self.assertIn('params.frameRate = mode.fps', session)
        self.assertIn('initialized && pull_ready && cleanup_completed && reason.empty()', header)
        self.assertIn('moonlight-ffmpeg-h264-auto-config-v2', header)
        self.assertIn('std::to_string(probe.max_fps())', native)
        self.assertIn('row.mode.fps != expected.fps || !row.configured()) break;', probe)
        self.assertNotIn('INT_MAX', native)
        self.assertNotIn('VDS_FORCE_SOFTWARE', probe + session)
        request = source('engine/core/src/media_manager/requests.rs')
        self.assertIn('auth.remote_offer.lock().unwrap().as_ref() != Some(&r.offer)', request)
        self.assertIn('let hold = self.inner.platform.surface(r.surface_id)?', request)
        client = source('engine/media-client/src/session.rs')
        self.assert_order(section(client, 'async fn cleanup(', 'async fn run('),
                          '(client.library.stop)', 'owner.close()?', 'client.destroy()?')


if __name__ == '__main__':
    unittest.main(verbosity=2)
