# SPDX-License-Identifier: AGPL-3.0-only
"""首次协商/同VD/几何源码合同；纯文件检查，不启动编译器或设备。"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[3]
APP = 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/'
HOST = 'engine/host/android/'
CLIENT = 'engine/client/android/java/io/github/chenming0v0/oreach/media/client/'


def source(path):
    return (ROOT / path).read_text(encoding='utf-8')


def ordered(test, text, *parts):
    position = 0
    for part in parts:
        next_position = text.find(part, position)
        test.assertGreaterEqual(next_position, position, part)
        position = next_position + len(part)


class StreamConfigurationContractTest(unittest.TestCase):
    def test_start_freezes_before_async_and_closes_only_after_release(self):
        text = source(APP + 'AndroidMediaPort.kt')
        ordered(self, text, 'override suspend fun start', 'owner.begin(authorization)', 'coordinator.scope.async', 'held.starting.await()')
        ordered(self, text, 'private suspend fun releaseOwner', 'held.starting.join()', 'coordinator.stopAndAwait()', 'owner.closed(it.key)', 'owner = null')
        self.assertIn('owner.failed(it.key', text)
        self.assertIn('coordinator.streamConfiguration.owner', text)

    def test_start_uses_validated_frozen_preference_and_real_acceptance(self):
        text = source(APP + 'MediaCoordinator.kt')
        ordered(self, text, 'JSONObject(bindings.offer())', 'streamConfiguration.validate',
                'streamOptions(requireNotNull(streamAttempt).preference, audio)',
                'currentStreamConfiguration.submitted', 'bindings.startMedia')
        ordered(self, text, 'val operation = JSONObject(raw)', 'mediaId = target.mediaId', 'accepted.complete(raw)', 'owner.submitted')
        self.assertIn('stats.getLong("frames_presented") > 0', text)
        self.assertIn('!stats.isNull("last_presented_monotonic_us")', text)
        self.assertIn('poll(ticket, attempt)', text)
        self.assertIn('StreamConfigurationPolicy.options(preference, audio)', source(APP + 'MediaState.kt'))

    def test_exact_capabilities_cannot_combine_envelopes(self):
        text = source(APP + 'AndroidStreamConfiguration.kt')
        self.assertIn('firstOrNull { codec ->', text)
        for field in ['mode.width <= codec.getInt("max_width")', 'mode.height <= codec.getInt("max_height")', 'mode.fps <= codec.getInt("max_fps")']:
            self.assertIn(field, text)
        self.assertIn('StreamModeEvidenceLevel.LegacyOfferEnvelope', text)
        self.assertIn('StreamModeEvidenceLevel.DeviceDeclared', text)
        self.assertNotIn('ConfirmedStream(', text)
        self.assertNotIn('maxOf', text)

    def test_selected_decoder_and_real_configured_decoder_are_checked(self):
        text = source(CLIENT + 'MoonlightCapabilities.java')
        self.assertIn('findProbableSafeDecoder', text)
        self.assertIn('{30, 60, 90, 120, 144}', text)
        self.assertIn('if (!supports(info, 1280, 720, candidate)) break;', text)
        setup = source(CLIENT + 'MoonlightDecoder.java')
        ordered(self, setup, 'MoonlightAccess.avc(renderer)', 'MoonlightCapabilities.supports(selected', 'renderer.setup(', 'MoonlightAccess.codec(renderer).getCodecInfo()', 'MoonlightCapabilities.supports(actual')

    def test_encoder_selection_is_shared_and_precise(self):
        selection = source(HOST + 'java/io/github/chenming0v0/oreach/media/host/EncoderSelection.java')
        for token in ['COLOR_FormatSurface', 'AVCProfileBaseline', 'getWidthAlignment()', 'getHeightAlignment()',
                      'areSizeAndRateSupported(width, height, fps)', 'getBitrateRange().contains(bitrateBps)',
                      'Build.VERSION.SDK_INT < 29', 'sourceRefreshRate < fps']:
            self.assertIn(token, selection)
        self.assertIn('EncoderSelection.candidates', source(APP + 'host/CapturePreparation.kt'))
        encoder = source(HOST + 'java/io/github/chenming0v0/oreach/media/host/EncoderBridge.java')
        self.assertIn('EncoderSelection.candidates', encoder)
        self.assertIn('candidate.getCodecInfo()', encoder)
        self.assertNotIn('.clamp(', encoder)
        self.assertNotIn('Math.min(maxBitrate', encoder)

    def test_surface_fps_and_color_contract(self):
        encoder = source(HOST + 'java/io/github/chenming0v0/oreach/media/host/EncoderBridge.java')
        for token in ['MediaFormat.createVideoFormat("video/avc", width, height)', 'setInteger(MediaFormat.KEY_FRAME_RATE, fps)',
                      'setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, (float) fps)', 'KEY_MAX_B_FRAMES, 0',
                      'KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline', 'COLOR_STANDARD_BT709',
                      'COLOR_TRANSFER_SDR_VIDEO', 'COLOR_RANGE_LIMITED', 'KEY_REPEAT_PREVIOUS_FRAME_AFTER']:
            self.assertIn(token, encoder)
        self.assertNotIn('KEY_CAPTURE_RATE', encoder)
        self.assertIn('JSONObject.NULL', encoder)

    def test_launch_is_idempotent_and_does_not_configure_encoder(self):
        text = source(HOST + 'native/apps_android.cpp')
        prepare = text.split('bool prepare_display(', 1)[1].split('bool accept_stream(', 1)[0]
        self.assertIn('same_mode(h->pending_stream', prepare)
        self.assertIn('stream_can_configure(*h)', prepare)
        self.assertIn('!h.stream_accepted ||', source(HOST + 'native/stream_change.cpp'))
        self.assertNotIn('CallObjectMethod', prepare)
        self.assertNotIn('configureStream', prepare)
        self.assertIn('prepare_display(*session)', text)
        patch = source('third_party/media/patches/sunshine-android/0001-android-platform-lifecycle.patch')
        self.assertEqual(patch.count('prepare_display(*launch_session)'), 2)

    def test_rtsp_configuration_precedes_allocation_after_normalization(self):
        patch = source('third_party/media/patches/sunshine-android/0001-android-platform-lifecycle.patch')
        ordered(self, patch, 'config.monitor.bitrate = (int) configuredBitrateKbps;', '!oreach::android_host::accept_stream')
        native = source(HOST + 'native/apps_android.cpp')
        ordered(self, native.split('bool accept_stream', 1)[1], 'session_count()!=0', 'same_mode(h->pending_stream', 'h->stream_configuring=true',
                '"configureStream","(IIII)Ljava/lang/String;"', 'env.check()', 'actual.at("configured")', 'h->accepted_stream=')
        self.assertIn('h->stop_request("failed")', native)

    def test_same_virtual_display_and_single_use_consent(self):
        bridge = source(APP + 'host/HostCaptureBridge.kt')
        service = source(APP + 'host/ProjectionService.kt')
        self.assertEqual(bridge.count('projection.createVirtualDisplay('), 1)
        self.assertEqual(service.count('manager.getMediaProjection('), 1)
        self.assertIn('consumed.compareAndSet(false, true)', bridge)
        self.assertNotIn('consumed.set(false)', bridge)
        self.assertNotIn('live.set(true)', bridge)
        self.assertIn('current.resize(width, height, densityDpi)', bridge)
        ordered(self, bridge, 'current.resize(width, height, densityDpi)', 'check(isAuthorized())', 'current.surface = surface', 'if (!isAuthorized()) { current.surface = null')

    def test_reconfigure_releases_old_encoder_before_new_and_rechecks_stop(self):
        text = source(APP + 'host/CaptureStreamConfiguration.kt')
        ordered(self, text, 'pauseInput()', 'detach()', 'old.encoder.joinDrain()', 'old.encoder.releaseCodec()', 'val next = EncoderBridge(handle)',
                'next.configure(width, height, fps, encoderBitrateKbps, old.encoder.name())', 'checkAuthorized()', 'attach(requireNotNull(next.inputSurface())',
                'checkAuthorized()', 'Installed(old.revision + 1', 'codec.requestSyncFrame()', 'checkAuthorized()', 'publishGeometry()', 'checkAuthorized()')
        self.assertNotIn('stopAndJoin(', text)
        self.assertIn('old.encoder.setBitrate(bps)', text)
        self.assertIn('revoke()\n            throw failure', text)

    def test_native_capture_and_input_use_accepted_geometry_and_revision(self):
        video = source(HOST + 'native/video_mediacodec.cpp')
        self.assertIn('accepted=h->accepted_stream', video)
        self.assertIn('config.bitrate==accepted.encoder_bitrate_kbps', video)
        self.assertIn('values[2])==accepted.revision', video)
        self.assertIn('port.env_logical_width=accepted.width', video)
        self.assertIn('port.env_logical_height=accepted.height', video)
        self.assertNotIn('std::clamp(config.bitrate', video)
        mouse = source(HOST + 'native/input_android.cpp')
        self.assertNotRegex(mouse, r'\b(1279|719|640|360)\b')
        self.assertEqual(mouse.count('p->x/p->max_x,p->y/p->max_y'), 2)
        self.assertIn('value.revision!=config.revision', mouse)

    def test_new_mapping_discards_old_events_and_finishes_gesture_first(self):
        text = source(APP + 'host/AccessibilityInputBridge.kt')
        self.assertIn('val mapping: Long', text)
        self.assertIn('event.mapping != mappingRevision', text)
        self.assertIn('mappingRevision == mapping', text)
        ordered(self, text, 'internal fun updateGeometry', 'active = false; queue.clear(); mappingRevision++', 'geometry = value', 'finishStroke(service)')
        self.assertIn('pendingActivation && !closed && authorized()', text)
        self.assertIn('internal fun pauseAndJoin()', text)
        geometry = source(APP + 'host/DisplayInputGeometry.kt')
        for token in ['videoWidth', 'videoHeight', 'captureWidth', 'captureHeight', 'displayWidth', 'displayHeight', 'rotation', 'revision']:
            self.assertIn(token, geometry)
        self.assertIn('captureWidth != displayWidth || captureHeight != displayHeight', geometry)

    def test_idr_generation_and_stop_order(self):
        text = source(HOST + 'java/io/github/chenming0v0/oreach/media/host/EncoderBridge.java')
        self.assertIn('syncRevision.incrementAndGet(); frames.clear()', text)
        self.assertIn('frame.revision != syncRevision.get()', text)
        self.assertIn('avc = parameters(outputFormat); partial.reset(); partialPts = -1', text)
        self.assertIn('pts <= lastPts', text)
        native = source(HOST + 'native/sunshine_core_adapter.cpp')
        ordered(self, native, 'void Host::join()', 'rtsp_thread.join()', 'rtsp_stream::terminate_sessions()', 'bridge_void("stopAndJoin")')
        bridge = source(APP + 'host/HostCaptureBridge.kt')
        ordered(self, bridge, 'fun stopAndJoin()', 'stream.joinDrain()', 'input.releaseAndJoin()', 'display?.release()', 'stream.releaseCodecs()', 'stopProjection()')

    def test_existing_media_regressions_and_new_instrumentation_remain(self):
        tests = source('androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media/host/HostSystemTests.kt')
        for name in ['consumedApi34ConsentCannotCreateAnotherDisplay', 'realThirtySecondCaptureAndInputThenRestart',
                     'frameworkProjectionStopRevokesAndReleasesOwner', 'consentStopAndRotation', 'deniedConsentNeverBecomesReady']:
            self.assertIn(name, tests)
        configured = source('androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media/AndroidStreamConfigurationTest.kt')
        self.assertIn('MediaClientUserPathTest().realClientUserPath()', configured)
        self.assertIn('FormalMediaClientTest().realPhoneAppClient()', configured)
        self.assertIn('port.changeCurrent', configured)
        self.assertIn('surfaceField.getLong(app.media) == surface', configured)


if __name__ == '__main__':
    unittest.main()
