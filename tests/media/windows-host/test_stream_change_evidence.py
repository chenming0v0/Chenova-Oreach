# SPDX-License-Identifier: AGPL-3.0-only
"""证据验证器的文件/mock反例；这些数据不代表真实媒体执行。"""
import copy
import json
import base64
import hashlib
import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch
from stream_change_evidence import verify_pair, session_events, verify_sources, read_ack_capture, verify_directory
import run_stream_change


def fixture():
    source = 'a'*40
    target = dict(schema_version=1, media_id=42, generation=9)
    context = dict(media_id=42, wire_media_id=77, generation=9, session_id='approved')
    baseline = dict(route=dict(route_id=3, context=context, kind='quic'), selected_app=dict(app_id=1, app_name='Desktop'),
                    context=context, phase='streaming', statistics=dict(frames_presented=10, audio_frames_played=100))
    initial = dict(stream_revision=1, session_id='approved', capability=dict(can_change_current=True), observed=dict(host=None, decoder=None))
    client = dict(kind='windows_same_approval_engine', role='client', source_sha=source, closed=True, surface_released=True,
                  session_id='approved', authorization_id=4, target=target, rows=[])
    host = dict(client, role='host', rows=[])
    initialize = dict(kind='initialize', session_id='approved', generation=9, wire_media_id=77, stream_revision=1)
    events, pipe = [], [dict(direction='command',payload=initialize),dict(direction='reply',payload=dict(kind='initialize',status='pending'))]
    def event(kind, serial, revision, permit=None, observation=None):
        events.append(dict(sequence=len(events)+1, event=kind, session_serial=serial, stream_revision=revision,
                           process_instance='b'*32, permit_id=permit, observation=observation))
    acks = []
    event('allocated',1,1)
    for revision,budget in ((2,14000),(3,8000)):
        request = f'{revision:032x}'; permit = f'{revision+10:032x}'
        options = dict(width=1280,height=720,fps=30,bitrate_kbps=budget,codec='h264',bit_depth=8,hdr=False,audio='stereo',packet_size=1024)
        normalized = 11800 if budget == 14000 else 6400
        h = dict(source='sunshine_encoder_session',process_instance='b'*32,session_serial=revision,config_revision=revision+5,probe_round=revision,
                 encoder='libx264',backend='software',rtsp_budget_kbps=budget,rtsp_encoder_bitrate_kbps=normalized,
                 accepted=dict(width=1280,height=720,fps=30,encoder_bitrate_bps=normalized*1000),
                 actual=dict(width=1280,height=720,fps_num=30,fps_den=1,encoder_bitrate_bps=normalized*1000), first_idr_pts_us=None)
        if revision == 2:
            original = copy.deepcopy(h); original.update(session_serial=1, config_revision=1, rtsp_budget_kbps=8000, rtsp_encoder_bitrate_kbps=6400)
            original['accepted']['encoder_bitrate_bps']=6400000; original['actual']['encoder_bitrate_bps']=6400000
            event('configured',1,1,observation=original)
        d = dict(source='avcodec_receive_frame',sink_instance=revision+100,decoder_serial=1,frame_index=0,pts_us=2**64-1,
                 coded_width=1280,coded_height=736,visible_width=1280,visible_height=720,implementation='moonlight-h264-software')
        p = {k:d[k] for k in ('sink_instance','decoder_serial','frame_index','pts_us')}; p['monotonic_us']=1000*revision
        status = dict(schema_version=2,outcome='applied',phase='stable',stream_revision=revision,applied_revision=revision,
                      from_stream_revision=revision-1,to_stream_revision=revision,current_stream_usable=True,cleanup_pending=False,
                      remaining_ms=None,error=None,missing_evidence=[],requested=options,observed=dict(host=h,decoder=d,first_presented=p,measured=None),
                      session_id='approved',target=target,request_id=request)
        snapshot=copy.deepcopy(baseline); snapshot['statistics']=dict(frames_presented=revision*20,audio_frames_played=revision*1000)
        client['rows'].append(dict(status=status,snapshot=snapshot,authorization_id=4,surface_id=5,hwnd=2**48+1,volume=57,window_style=0x90000000,release_all=dict(accepted_count=1)))
        for kind,result in (('arm','prepared'),('drain_arm','joined_and_armed'),('finish','finished')):
            command=dict(kind=kind,session_id='approved',generation=9,wire_media_id=77,request_id=request,permit_id=permit,old_session_serial=revision-1,from_stream_revision=revision-1,to_stream_revision=revision)
            if kind=='arm':command['options']=copy.deepcopy(options)
            pipe.extend([dict(direction='command',payload=command),dict(direction='reply',payload=dict(kind=kind,request_id=request,permit_id=permit,status=result,error=None))])
        event('disconnected',revision-1,revision-1,permit)
        event('joined',revision-1,revision-1,permit)
        event('allocated',revision,revision,permit)
        event('configured',revision,revision,permit,copy.deepcopy(h))
        acks.append(dict(schema='oreach.stream-control',version=2,session_id='approved',generation=9,wire_media_id=77,
                         request_id=request,from_stream_revision=revision-1,to_stream_revision=revision,
                         body=dict(kind='result_ack',permit_id=permit,status='applied')))
    return dict(client=client,host=host,initial=initial,baseline=baseline,pipe=pipe,events=events,acks=acks,source_sha=source)


class StreamChangeEvidenceTests(unittest.TestCase):
    def rejects(self, change):
        value=fixture(); change(value)
        with self.assertRaises((ValueError,KeyError,TypeError)):
            verify_pair(**value)

    def test_full_same_approval_two_switches_with_unsigned_pts(self):
        self.assertEqual(verify_pair(**fixture())['final_stream_revision'],3)

    def test_every_missing_actual_field_is_rejected(self):
        for field in ('width','height','fps_num','fps_den','encoder_bitrate_bps'):
            with self.subTest(field=field):
                self.rejects(lambda v: v['client']['rows'][0]['status']['observed']['host']['actual'].__setitem__(field,None))

    def test_request_budget_cannot_replace_encoder_target(self):
        self.rejects(lambda v: v['client']['rows'][0]['status']['observed']['host']['actual'].__setitem__('encoder_bitrate_bps',14000000))

    def test_old_sink_cannot_complete_second_revision(self):
        def change(v):
            o=v['client']['rows'][1]['status']['observed'];o['decoder']['sink_instance']=102;o['first_presented']['sink_instance']=102
        self.rejects(change)

    def test_old_host_config_cannot_be_relabelled(self):
        self.rejects(lambda v: v['client']['rows'][1]['status']['observed']['host'].__setitem__('session_serial',2))

    def test_foreign_frame_or_crop_is_rejected(self):
        for field in ('frame_index','pts_us','sink_instance','decoder_serial'):
            with self.subTest(field=field):
                self.rejects(lambda v: v['client']['rows'][0]['status']['observed']['first_presented'].__setitem__(field,999))
        self.rejects(lambda v: v['client']['rows'][0]['status']['observed']['decoder'].__setitem__('visible_height',736))

    def test_statistics_never_replace_first_frame(self):
        self.rejects(lambda v: v['client']['rows'][0]['status']['observed'].__setitem__('first_presented',None))

    def test_stop_latched_or_pending_cannot_pass_as_applied(self):
        self.rejects(lambda v: v['client']['rows'][0]['status'].__setitem__('phase','stopping'))
        self.rejects(lambda v: v['client']['rows'][0]['status'].__setitem__('outcome','pending'))

    def test_surface_route_and_authorization_must_remain_identical(self):
        for field in ('authorization_id','surface_id','hwnd'):
            with self.subTest(field=field):
                self.rejects(lambda v: v['client']['rows'][1].__setitem__(field,99))
        self.rejects(lambda v: v['client']['rows'][1]['snapshot']['route'].__setitem__('route_id',99))

    def test_host_join_proof_requires_slot_event_and_native_reply(self):
        self.rejects(lambda v: next(e for e in v['events'] if e['event']=='joined').__setitem__('event','disconnected'))
        self.rejects(lambda v: next(e['payload'] for e in v['pipe'] if e['direction']=='reply' and e['payload']['kind']=='drain_arm').__setitem__('status','prepared'))

    def test_missing_finish_ack_cannot_be_hidden_by_applied(self):
        self.rejects(lambda v: next(e['payload'] for e in v['pipe'] if e['direction']=='reply' and e['payload']['kind']=='finish').__setitem__('status','failed'))

    def test_applied_requires_independent_authenticated_final_ack(self):
        self.rejects(lambda v: v['acks'].clear())
        self.rejects(lambda v: v['acks'][1].__setitem__('request_id','0'*32))
        self.rejects(lambda v: v['acks'][0]['body'].__setitem__('permit_id','0'*32))
        self.rejects(lambda v: v['acks'][0].__setitem__('generation',10))

    def test_raw_configured_event_must_match_the_receipt(self):
        self.rejects(lambda v: next(e['observation'] for e in v['events'] if e['event']=='configured' and e['session_serial']==2)['actual'].__setitem__('encoder_bitrate_bps',1))

    def test_same_process_and_source_are_required(self):
        self.rejects(lambda v: v['events'][-1].__setitem__('process_instance','c'*32))
        self.rejects(lambda v: v['host'].__setitem__('source_sha','c'*40))

    def test_audio_release_all_and_full_stop_are_required(self):
        self.rejects(lambda v: v['client']['rows'][1]['snapshot']['statistics'].__setitem__('audio_frames_played',100))
        self.rejects(lambda v: v['client']['rows'][0]['release_all'].__setitem__('accepted_count',0))
        self.rejects(lambda v: v['client'].__setitem__('closed',False))

    def test_initial_budget_and_pipe_identity_must_be_observed(self):
        self.rejects(lambda v: v['events'][1]['observation'].__setitem__('rtsp_budget_kbps',14000))
        self.rejects(lambda v: v['pipe'][0]['payload'].__setitem__('session_id','other'))
        self.rejects(lambda v: v['client']['rows'][1].__setitem__('window_style',0x90cf0000))

    def test_event_parser_keeps_only_structured_session_rows(self):
        v=fixture(); text='unrelated\n'+'\n'.join('[time]: Info: OREACH_STREAM_SESSION_V2 '+json.dumps(e) for e in v['events'])
        self.assertEqual(session_events(text),v['events'])

    def test_two_runners_must_use_identical_candidate_binaries(self):
        base = dict(status='role_completed_awaiting_pair_verification',source_sha='a'*40,exit_code=0,skips=0,
                    contract_sha=run_stream_change.CONTRACT,runtime_sha='b'*40,ornova_profile_sha='c'*40,
                    producer_sha256='d'*64,binaries={'oreach_engine.dll':'e'*64})
        client, host = dict(base,role='client'), dict(base,role='host')
        verify_sources(client,host,'a'*40)
        host['binaries']={'oreach_engine.dll':'f'*64}
        with self.assertRaises(ValueError):verify_sources(client,host,'a'*40)

    def test_failed_or_skipped_runner_cannot_reuse_old_success(self):
        base = dict(status='role_completed_awaiting_pair_verification',source_sha='a'*40,exit_code=0,skips=0,
                    contract_sha=run_stream_change.CONTRACT,runtime_sha='b'*40,ornova_profile_sha='c'*40,
                    producer_sha256='d'*64,binaries={'oreach_engine.dll':'e'*64})
        for field,value in [('exit_code',1),('skips',1),('status','failed')]:
            host=dict(base,role='host');host[field]=value
            with self.subTest(field=field),self.assertRaises(ValueError):verify_sources(dict(base,role='client'),host,'a'*40)

    def test_local_guard_precedes_every_build_or_media_action(self):
        with patch.object(run_stream_change.os, 'name', 'posix'), patch.object(run_stream_change.subprocess,'run',side_effect=AssertionError('禁止本机子进程')):
            with self.assertRaises(RuntimeError):run_stream_change.cloud_guard()



def capture_fixture(directory, envelopes=None):
    directory.mkdir(parents=True, exist_ok=True)
    header = dict(kind='capture_open', schema='oreach.stream-ack-evidence', version=1,
                  capture_id='f'*32, source_sha='a'*40, run_id='437', run_attempt='1',
                  session_id='approved', generation=9, role='client', profile=2, route_kind='quic',
                  queue_capacity=32, raw_encoding='base64-original-json-body')
    records = []
    for sequence, envelope in enumerate(fixture()['acks'] if envelopes is None else envelopes, 1):
        body = (' \n'+json.dumps(envelope, indent=2)+'\t').encode()
        records.append(dict(kind='result_ack', sequence=sequence, raw_size=len(body),
                            raw_sha256=hashlib.sha256(body).hexdigest(), raw_body_base64=base64.b64encode(body).decode(),
                            envelope=envelope))
    path = directory/('ack-'+header['capture_id']+'.jsonl')
    write_capture(path, header, records)
    return path, header, records


def write_capture(path, header, records, **changes):
    raw = ''.join(json.dumps(row)+'\n' for row in [header]+records).encode()
    path.write_bytes(raw)
    seal = dict(kind='capture_closed', capture=header, dropped=0, status='complete', file=path.name,
                summary=dict(count=len(records), bytes=len(raw), sha256=hashlib.sha256(raw).hexdigest()))
    seal.update(changes)
    path.with_suffix('.closed.json').write_text(json.dumps(seal)+'\n', encoding='utf-8')


class AckCaptureTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path, self.header, self.records = capture_fixture(Path(self.temp.name)/'ack')

    def read(self, **identity):
        args = dict(source_sha='a'*40, run_id='437', run_attempt='1')
        args.update(identity)
        return read_ack_capture(self.path, **args)

    def test_original_bytes_and_closed_manifest_are_both_required(self):
        self.assertEqual(self.read(), fixture()['acks'])
        self.path.with_suffix('.closed.json').unlink()
        with self.assertRaises(FileNotFoundError): self.read()

    def test_queue_overflow_and_io_flush_failure_are_rejected(self):
        for changes in (dict(dropped=1), dict(status='failed', error='capture_io_failed'), dict(status='failed', summary=None)):
            with self.subTest(changes=changes):
                write_capture(self.path, self.header, self.records, **changes)
                with self.assertRaises(ValueError): self.read()

    def test_source_run_attempt_and_auth_must_match(self):
        for changes in (dict(source_sha='b'*40), dict(run_id='438'), dict(run_attempt='2')):
            with self.subTest(changes=changes), self.assertRaises(ValueError): self.read(**changes)
        self.header['generation'] = 10
        write_capture(self.path, self.header, self.records)
        with self.assertRaises(ValueError): self.read()

    def test_truncated_bytes_missing_ack_and_reordered_records_are_rejected(self):
        self.path.write_bytes(self.path.read_bytes()[:-5])
        with self.assertRaises((ValueError, KeyError)): self.read()
        write_capture(self.path, self.header, [])
        with self.assertRaises(ValueError): self.read()
        write_capture(self.path, self.header, self.records[::-1])
        with self.assertRaises(ValueError): self.read()
        value = fixture(); value['acks'].reverse()
        with self.assertRaises(ValueError): verify_pair(**value)
        value = fixture(); value['acks'].append(value['acks'][0])
        with self.assertRaises(ValueError): verify_pair(**value)

    def test_projection_or_raw_byte_tampering_is_rejected(self):
        self.records[0]['envelope']['body']['permit_id'] = '0'*32
        write_capture(self.path, self.header, self.records)
        with self.assertRaises(ValueError): self.read()
        self.records[0]['raw_body_base64'] = base64.b64encode(b'{}').decode()
        write_capture(self.path, self.header, self.records)
        with self.assertRaises(ValueError): self.read()

    def test_same_named_status_or_local_finish_never_substitutes_ack(self):
        value = fixture()
        for replacement in (value['client']['rows'][0]['status'], value['pipe'][-1]['payload']):
            replacement = dict(replacement, kind='result_ack')
            body = json.dumps(replacement).encode()
            record = dict(kind='result_ack', sequence=1, raw_size=len(body), raw_sha256=hashlib.sha256(body).hexdigest(),
                          raw_body_base64=base64.b64encode(body).decode(), envelope=replacement)
            write_capture(self.path, self.header, [record])
            with self.assertRaises((ValueError, KeyError)): self.read()

    def test_runner_seals_capture_including_the_close_file(self):
        root = Path(self.temp.name)
        client, host = root/'client', root/'host'
        client.mkdir(); host.mkdir()
        v = fixture()
        path, _, _ = capture_fixture(client/'ack')
        files = {'client-result.json':v['client'], 'initial-status.json':v['initial'], 'initial-snapshot.json':v['baseline']}
        for name, value in files.items(): (client/name).write_text(json.dumps(value), encoding='utf-8')
        (client/'client-status.jsonl').write_text(''.join(json.dumps(r['status'])+'\n' for r in v['client']['rows']), encoding='utf-8')
        (host/'host-result.json').write_text(json.dumps(v['host']), encoding='utf-8')
        (host/'oreach-stream-events.jsonl').write_text(''.join(json.dumps(r)+'\n' for r in v['pipe']), encoding='utf-8')
        (host/'oreach-stream-stdout.log').write_text(''.join('OREACH_STREAM_SESSION_V2 '+json.dumps(r)+'\n' for r in v['events']), encoding='utf-8')
        for directory, role in ((client, 'client'), (host, 'host')):
            report = dict(status='role_completed_awaiting_pair_verification', role=role, source_sha='a'*40,
                          run_id='437', run_attempt='1', exit_code=0, skips=0, contract_sha=run_stream_change.CONTRACT,
                          runtime_sha='b'*40, ornova_profile_sha='c'*40, producer_sha256='d'*64, binaries={'engine':'e'*64},
                          artifacts={p.relative_to(directory).as_posix():hashlib.sha256(p.read_bytes()).hexdigest()
                                     for p in directory.rglob('*') if p.is_file()})
            if role == 'client': report['ack_log'] = path.relative_to(directory).as_posix()
            (directory/'runner.json').write_text(json.dumps(report), encoding='utf-8')
        self.assertEqual(verify_directory(client, host, path, 'a'*40)['switches'], 2)
        path.with_suffix('.closed.json').write_text('{}', encoding='utf-8')
        with self.assertRaises(ValueError): verify_directory(client, host, path, 'a'*40)


if __name__=='__main__':
    unittest.main()
