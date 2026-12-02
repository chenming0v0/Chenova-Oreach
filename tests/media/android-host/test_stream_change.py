# SPDX-License-Identifier: AGPL-3.0-only
"""397生命周期源码绑定与独立事件模型；不编译或运行媒体。"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[3]
HOST = ROOT / 'engine/host/android'
APP = ROOT / 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media'
CLIENT = ROOT / 'engine/client/android'


class Lifecycle:
    """模型只表达真实必须先后的资源事件，不合成设备回执。"""
    def __init__(self):
        self.live=True;self.serial=1;self.revision=1;self.phase='stable';self.permit=None
        self.joined=False;self.reset=False;self.removed=False;self.stop_expected=False;self.events=[]
    def prepare(self, permit, old):
        if not self.live or self.phase!='stable' or old!=self.serial:raise ValueError('stale/busy')
        self.permit=permit;self.phase='prepared'
    def stop(self):self.live=False;self.events.append('stop')
    def ended(self, serial, normal):
        self.stop_expected=bool(self.live and self.permit and serial==self.serial and normal)
        if not self.stop_expected:self.stop()
    def drain(self, permit):
        if not self.live or permit!=self.permit:raise ValueError('stale/stop')
        self.phase='draining'
    def threads_joined(self):self.joined=True;self.events.append('join')
    def input_reset(self):
        if not self.joined:raise ValueError('input before join')
        self.reset=True;self.events.append('input')
    def slot_removed(self):
        if not self.reset:raise ValueError('slot before reset')
        self.removed=True;self.events.append('remove')
    def arm(self):
        if not self.live or not self.removed or not self.stop_expected:raise ValueError('not quiescent')
        self.phase='armed';self.events.append('arm')
    def consume(self, permit):
        if not self.live or self.phase!='armed' or permit!=self.permit:raise ValueError('invalid permit')
        self.serial+=1;self.revision+=1;self.phase='starting';self.events.append('alloc')
    def finish(self):
        if not self.live or self.phase!='starting':raise ValueError('stopped')
        self.phase='stable';self.permit=None;self.joined=self.reset=self.removed=False;self.events.append('finish')


class LifecycleTests(unittest.TestCase):
    def drained(self):
        value=Lifecycle();value.prepare('a',1);value.ended(1,True);value.drain('a')
        value.threads_joined();value.input_reset();value.slot_removed();return value
    def test_double_change_keeps_authorization_and_advances_serial(self):
        value=Lifecycle()
        for serial,permit in ((1,'a'),(2,'b')):
            value.prepare(permit,serial);value.ended(serial,True);value.drain(permit)
            value.threads_joined();value.input_reset();value.slot_removed();value.arm();value.consume(permit);value.finish()
        self.assertTrue(value.live);self.assertEqual((value.serial,value.revision),(3,3))
    def test_old_or_unknown_disconnect_stops(self):
        for serial,normal in ((1,False),(2,True)):
            v=Lifecycle();v.prepare('a',1);v.ended(serial,normal);self.assertFalse(v.live)
    def test_unprepared_normal_disconnect_stops(self):
        v=Lifecycle();v.ended(1,True);self.assertFalse(v.live)
    def test_join_alone_is_not_quiescent(self):
        v=Lifecycle();v.prepare('a',1);v.ended(1,True);v.threads_joined()
        with self.assertRaises(ValueError):v.arm()
    def test_slot_cannot_precede_input_reset(self):
        v=Lifecycle();v.threads_joined()
        with self.assertRaises(ValueError):v.slot_removed()
    def test_wrong_permit_and_duplicate_consume_reject(self):
        v=self.drained();v.arm()
        with self.assertRaises(ValueError):v.consume('b')
        v.consume('a')
        with self.assertRaises(ValueError):v.consume('a')
    def test_stop_wins_at_every_transaction_phase(self):
        prefixes={'validating':0,'preparing':1,'peer_prepared':2,'draining':3,'committing':6,'starting':7,'awaiting_receipts':8,'finalizing':8}
        for phase,length in prefixes.items():
            with self.subTest(phase=phase):
                v=Lifecycle()
                actions=[lambda:v.prepare('a',1),lambda:v.ended(1,True),lambda:v.drain('a'),v.threads_joined,
                         v.input_reset,v.slot_removed,v.arm,lambda:v.consume('a')]
                for action in actions[:length]:action()
                serial=v.serial;v.stop()
                with self.assertRaises(ValueError):v.consume('a')
                with self.assertRaises(ValueError):v.finish()
                self.assertEqual(v.serial,serial)
    def test_system_revocation_before_and_after_attach(self):
        for attached in (False,True):
            v=self.drained();v.arm();v.stop()
            if not v.live:attached=False
            self.assertFalse(attached)
            with self.assertRaises(ValueError):v.consume('a')


class SourceTests(unittest.TestCase):
    def setUp(self):
        self.native=(HOST/'native/stream_change.cpp').read_text()
        self.patch=(ROOT/'third_party/media/patches/sunshine-android/0002-stream-rtsp-dependency.patch').read_text()
    def test_private_parser_does_not_call_v1_parse(self):
        boundary=self.native.split('extern "C" int32_t')[1]
        self.assertNotIn('parse(request)',boundary)
        self.assertIn('Json::parse(request->data,request->data+request->len)',boundary)
    def test_buffer_retry_cache_precedes_mutations(self):
        text=self.native.split('const auto cache=')[1]
        self.assertLess(text.index('s.replies.find(cache)'),text.index('s.phase="prepared"'))
        self.assertIn('it->second.first==q',text)
    def test_expected_stop_uses_exact_serial_and_cause(self):
        for required in ('s.session==session','s.transaction.at("old_session_serial")==s.serial',
                         '(s.normal_end || controlled_stop==session)','std::chrono::steady_clock::now()<s.deadline'):
            self.assertIn(required,self.native)
        self.assertIn('if(!expected && !h->interrupted)h->stop_request("peer_closed")',self.native)
        self.assertIn('StreamStartGuard start_guard(&session)',self.patch)
        self.assertIn('std::scoped_lock lock(mutex,stream_mutex)',(HOST/'native/sunshine_core_adapter.cpp').read_text())
    def test_real_join_input_and_slot_hooks_are_controlled_patch(self):
        for required in ('stream_disconnected(session)','stream_stopping(&session)','stream_joined(&session)',
                         'stream_allocated(session.get(), launch_session)','stream_slot_removed(serial)',
                         'boost::asio::post(io_context','joined.get()','stream_release_input()'):
            self.assertIn(required,self.patch)
        self.assertIn('input->input_queue.clear()',self.patch)
    def test_raw_budget_is_saved_before_normalization(self):
        self.assertIn('const auto android_requested_budget_kbps = configuredBitrateKbps;',self.patch)
        self.assertIn('session, android_requested_budget_kbps, config.packetsize',self.patch)
    def test_actual_never_copies_accepted(self):
        for key in ('output_width','output_height','output_frame-rate','output_bitrate'):
            self.assertIn('positive(actual,"'+key+'")',self.native)
        java=(HOST/'java/io/github/chenming0v0/oreach/media/host/EncoderBridge.java').read_text()
        setter=java.split('public void setBitrate')[1].split('public JSONObject observation')[0]
        self.assertIn('observedFormat = null',setter)
        self.assertIn('freshFps ? observedNumber',java)
        self.assertIn('freshBitrate ? observedNumber',java)
    def test_capture_is_one_shot_with_explicit_permit(self):
        source=(APP/'host/CaptureStreamConfiguration.kt').read_text()
        for text in ('check(!accepted)','installed?.revision == permit.revision','consumedPermits.add(permitId)',
                     'installed !== current || reconfiguring','old.encoder.joinDrain()','old.encoder.releaseCodec()'):
            self.assertIn(text,source)
        self.assertNotIn('accepted = false',source.split('@Synchronized fun configurePrepared')[1])
    def test_input_reset_failure_interrupts_capture(self):
        body=self.native.split('void stream_release_input()')[1].split('void stream_watchdog')[0]
        self.assertIn('h->stop_request("failed")',body)
        bridge=(APP/'host/HostCaptureBridge.kt').read_text()
        release=bridge.split('fun releaseInput()')[1].split('fun interrupt()')[0]
        self.assertIn('input.pauseAndJoin()',release);self.assertNotIn('input.release()',release)
    def test_stream_cancellation_does_not_start_session_watcher(self):
        source=(HOST/'src/stream_change.rs').read_text()
        self.assertNotIn('Self::watch',source);self.assertNotIn('host_interrupt_v1',source)
        self.assertIn('HostQuiescent::after_join(permit)',source)
        self.assertIn('operation.cancellation.is_cancelled()',source)
    def test_ticket_binds_factory_owner_and_close_lock(self):
        source=(CLIENT/'src/stream_observation.rs').read_text()
        for required in ('ObservationTicket::reserved','native_context','state.handle != handle','state.lock().unwrap()',
                         'reservation.ticket != ticket','frame.pts_us != decoder.pts_us'):
            self.assertIn(required,source)
        sink=(CLIENT/'src/sink.rs').read_text()
        self.assertLess(sink.index('observations.before_create(context)'),sink.index('(self.library.create)'))
        self.assertLess(sink.index('(self.library.create)'),sink.index('observations.bind(handle'))
    def test_platform_uses_same_controller_and_barrier(self):
        source=(APP/'MediaCoordinator.kt').read_text()
        for required in ('barrier = { currentStreamConfiguration.controller.inputBarrier }',
                         'productionInput.capture(target, releaseOnly)', 'productionInput.send(queued.ticket)',
                         'productionInput.serialized { native.request(operation, payload) }',
                         'currentStreamConfiguration.retire(streamAttempt)',
                         'currentStreamConfiguration.submitted(requireNotNull(streamAttempt), options)'):
            self.assertIn(required,source)
        helper=(APP/'AndroidProductionInput.kt').read_text()
        self.assertIn('val token = gate?.capture(target)',helper)
        self.assertIn('gate.send(it, send)',helper)
        self.assertIn('permission.value === ticket.permission',helper)
        self.assertNotIn('CurrentStreamInputBarrier(',helper)
        self.assertNotIn('CurrentStreamConfigurationController(',helper)
        self.assertIn('coordinator.currentStreamConfiguration.controller',(APP/'AndroidMediaPort.kt').read_text())
    def test_surface_audio_rebind_restores_before_pcm(self):
        java=(CLIENT/'java/io/github/chenming0v0/oreach/media/client/NativeBridge.java').read_text()
        self.assertLess(java.index('audioBinding.reattach()'),java.index('SessionAudioOutput.attach(surface, audio)'))
        self.assertIn('audio.setVolume(audioBinding.volume())',java)
        self.assertIn('audioBinding.rememberVolume(percent)',java)
        self.assertIn('audioCleanup() { audioStop();',java)

if __name__=='__main__':unittest.main(verbosity=2)
