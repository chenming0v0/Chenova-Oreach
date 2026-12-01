# SPDX-License-Identifier: AGPL-3.0-only
"""文件/内存反例，输入均为人工mock，不能当作设备证据。"""
import copy
import unittest
from stream_change_evidence import strict_applied, validate_documents, POSITIVE


def applied(revision, budget):
    serial = revision
    host = dict(source='mediacodec_output_format', process_instance='b'*32, session_serial=serial,
        config_revision=revision+1, probe_round=None, encoder='mock.encoder', backend='mock.encoder', rtsp_budget_kbps=budget,
        rtsp_encoder_bitrate_kbps=budget-1000, accepted=dict(width=1280, height=720, fps=30, encoder_bitrate_bps=(budget-1000)*1000),
        actual=dict(width=1280, height=720, fps_num=30, fps_den=1, encoder_bitrate_bps=(budget-1000)*1000), first_idr_pts_us=revision*100)
    decoder = dict(source='mediacodec_output_format', sink_instance=serial*10, decoder_serial=1, frame_index=0,
        pts_us=2**63+serial, coded_width=1280, coded_height=736, visible_width=1280, visible_height=720, implementation='mock.decoder')
    frame = {k:decoder[k] for k in ('sink_instance','decoder_serial','frame_index','pts_us')}; frame['monotonic_us']=100
    return dict(schema_version=2, session_id='session', target=dict(schema_version=1,media_id=7,generation=9), request_id=str(revision)*32,
        outcome='applied',phase='stable',stream_revision=revision,applied_revision=revision,from_stream_revision=revision-1,to_stream_revision=revision,
        requested=dict(width=1280,height=720,fps=30,bitrate_kbps=budget,codec='h264',bit_depth=8,hdr=False,audio='stereo',packet_size=1024),
        capability=dict(control_version=2,route_epoch_version=2,can_change_current=True,reason=None),
        current_stream_usable=True,cleanup_pending=False,remaining_ms=None,error=None,missing_evidence=[],
        observed=dict(host=host,decoder=decoder,first_presented=frame,measured=None))


def fixture():
    ctx=dict(session_id='session',media_id=7,generation=9,authorization_generation=9,peer_device_id='host-id',peer_public_key='host-key')
    identity=dict(capture_trace_id='trace',projection_identity=10,virtual_display_identity=20,virtual_display_id=3,
                  virtual_display_creations=1,capture_id=55)
    host=dict(attempt='attempt',case='positive',binding={},status='passed',closed=True,old_capture_rejected=True,old_input_rejected=True,
        context=dict(ctx,media_id=8,peer_device_id='client-id',peer_public_key='client-key'),capture_id=55,initial=identity,captures=[dict(identity,stream=dict(config_revision=n,first_idr_pts_us=n)) for n in (2,3,4)])
    client=dict(attempt='attempt',case='positive',binding={},status='passed',closed=True,surface_removed=True,context=ctx,
        context_after=ctx,surface_id=99,surface_after=99,volume=43,volume_after=43,statuses=[applied(2,14000),applied(3,8000)])
    names=['get_media_projection_call','get_media_projection_return','create_virtual_display_call','create_virtual_display_return',
           'configure_return','prepared_configure_return','prepared_configure_return','capture_closed']
    trace=[dict(sequence=i+1,monotonic_ns=i+1,trace_id='trace',event=n) for i,n in enumerate(names)]
    trace[1]['projection_identity']=10
    trace[3].update(virtual_display_identity=20,virtual_display_id=3)
    host['stream_fps']=client['stream_fps']=30
    host['initial']=dict(identity,system_trace=copy.deepcopy(trace[:4]))
    host['final']=dict(identity,system_trace=copy.deepcopy(trace))
    for index,capture in enumerate(host['captures']):
        capture.update(system_trace=copy.deepcopy(trace[:5+index]),audio_capture=True,audio_requested=True)
    native=[]
    for serial in (1,2,3):
        native.append(dict(event='stream_allocated',session_serial=serial,stream_revision=serial,process_instance='b'*32,request_id=str(serial)*32 if serial>1 else None))
        if serial>1:native.append(dict(event='stream_finished',session_serial=serial,stream_revision=serial,process_instance='b'*32,request_id=str(serial)*32))
        for kind in ('stream_threads_joined','stream_slot_removed'):
            native.append(dict(event=kind,session_serial=serial,stream_revision=serial,process_instance='b'*32))
    for index,status in enumerate(client['statuses']):
        receipt=status['observed']['host']; actual=receipt['actual']
        host['captures'][index+1]['stream'].update(encoder_name=receipt['encoder'],encoder_bitrate_kbps=receipt['rtsp_encoder_bitrate_kbps'],
            output_width=actual['width'],output_height=actual['height'],**{'output_frame-rate':actual['fps_num'],'output_bitrate':actual['encoder_bitrate_bps']})
        native.append(dict(event='stream_prepared',request_id=status['request_id'],permit_id=status['request_id'],process_instance='b'*32))
        native.append(dict(event='rtsp_accepted',permit_id=status['request_id'],capture_trace_id='trace',rtsp_budget_kbps=receipt['rtsp_budget_kbps'],
                           encoder_bitrate_kbps=receipt['rtsp_encoder_bitrate_kbps'],config_revision=receipt['config_revision']))
    return host,client,trace,native


class ReceiptTests(unittest.TestCase):
    def test_exact_actual_and_high_pts_are_valid(self):
        host,decoder=strict_applied(applied(2,14000));self.assertEqual(decoder['pts_us'],2**63+2)
    def test_each_missing_actual_field_rejects(self):
        for field in ('width','height','fps_num','fps_den','encoder_bitrate_bps'):
            with self.subTest(field=field):
                value=applied(2,14000);value['observed']['host']['actual'][field]=None
                with self.assertRaises(ValueError):strict_applied(value)
    def test_accepted_is_not_actual(self):
        value=applied(2,14000);value['observed']['host']['actual']={k:None for k in value['observed']['host']['actual']}
        with self.assertRaises(ValueError):strict_applied(value)
    def test_old_bitrate_rejects(self):
        value=applied(2,14000);value['observed']['host']['actual']['encoder_bitrate_bps']=7000000
        with self.assertRaises(ValueError):strict_applied(value)
    def test_recovery_serial_rejects_old_first_frame(self):
        value=applied(2,14000);value['observed']['decoder']['decoder_serial']=2
        with self.assertRaises(ValueError):strict_applied(value)
    def test_surface_or_setup_size_cannot_substitute(self):
        value=applied(2,14000);value['observed']['decoder']['visible_width']=640
        with self.assertRaises(ValueError):strict_applied(value)
    def test_missing_idr_rejects(self):
        value=applied(2,14000);value['observed']['host']['first_idr_pts_us']=None
        with self.assertRaises(ValueError):strict_applied(value)
    def test_pending_is_not_applied(self):
        value=applied(2,14000);value['outcome']='pending'
        with self.assertRaises(ValueError):strict_applied(value)


class PairTests(unittest.TestCase):
    def validate(self,values):
        return validate_documents(*values,case=POSITIVE,attempt='attempt',expected={},audio=True)
    def test_mock_double_change_contract(self):self.assertEqual(self.validate(fixture())['stream_revisions'],[1,2,3])
    def rejected(self,change):
        values=fixture();change(*values)
        with self.assertRaises((ValueError,StopIteration)):self.validate(values)
    def test_second_approval_rejects(self):self.rejected(lambda h,c,t,n:c['context_after'].update(session_id='new'))
    def test_second_virtual_display_rejects(self):self.rejected(lambda h,c,t,n:h['captures'][1].update(virtual_display_creations=2))
    def test_new_surface_rejects(self):self.rejected(lambda h,c,t,n:c.update(surface_after=100))
    def test_volume_reset_rejects(self):self.rejected(lambda h,c,t,n:c.update(volume_after=100))
    def test_same_request_rejects(self):self.rejected(lambda h,c,t,n:c['statuses'][1].update(request_id='2'*32))
    def test_old_sink_rejects(self):
        def change(h,c,t,n):
            for kind in ('decoder','first_presented'):c['statuses'][1]['observed'][kind]['sink_instance']=20
        self.rejected(change)
    def test_join_after_allocate_rejects(self):
        def change(h,c,t,n):n[2],n[3]=n[3],n[2]
        self.rejected(change)
    def test_no_host_finalize_rejects(self):self.rejected(lambda h,c,t,n:n.__setitem__(4,dict(n[4],event='wrong')))
    def test_incomplete_stop_rejects(self):self.rejected(lambda h,c,t,n:h.update(old_input_rejected=False))
    def test_duplicate_projection_call_rejects(self):self.rejected(lambda h,c,t,n:t.append(dict(t[0])))
    def test_raw_system_object_identity_rejects(self):self.rejected(lambda h,c,t,n:t[1].update(projection_identity=99))
    def test_raw_trace_summary_divergence_rejects(self):self.rejected(lambda h,c,t,n:h['final']['system_trace'][1].update(event='fabricated'))
    def test_wrong_fps_or_audio_rejects(self):
        self.rejected(lambda h,c,t,n:c['statuses'][0]['requested'].update(fps=60))
        self.rejected(lambda h,c,t,n:c['statuses'][0]['requested'].update(audio='muted'))
    def test_allocated_serial_must_match_receipt(self):self.rejected(lambda h,c,t,n:n[3].update(session_serial=99))
    def test_duplicate_join_rejects(self):self.rejected(lambda h,c,t,n:n.append(dict(n[1])))

if __name__=='__main__':unittest.main(verbosity=2)
