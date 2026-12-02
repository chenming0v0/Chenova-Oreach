# SPDX-License-Identifier: AGPL-3.0-only
"""组合文件门禁反例；所有夹具均为静态 JSON，不运行 JVM、应用或媒体。"""
import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from test_stream_change_evidence import fixture, capture_fixture
from test_hosted_pair import input_fixture
from hosted_pair_evidence import verify_hosted_pair
import run_stream_change as runner


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value)+'\n',encoding='utf-8')


def pair_fixture(root):
    media=fixture();inputs=input_fixture()
    for input_row,row in zip(inputs['result']['rows'],media['client']['rows']):
        previous=input_row['request_id'];input_row['request_id']=row['status']['request_id']
        row['release_all']['schema_version']=1
        for e in inputs['events']:
            body=e['body']
            if body.get('payload',{}).get('request_id')==previous:
                body['payload']['request_id']=row['status']['request_id']
    (root/'client').mkdir();(root/'host').mkdir()
    paths={
        'client/client-result.json':media['client'], 'host/host-result.json':media['host'],
        'client/initial-status.json':media['initial'], 'client/initial-snapshot.json':media['baseline'],
        'host/initial-snapshot.json':copy.deepcopy(media['baseline']),
        'client/input-result.json':inputs['result'],
        'client/surface-initial.json':{k:media['client']['rows'][0][k] for k in ('authorization_id','surface_id','hwnd')},
    }
    ports=dict(http=47989,https=47984,rtsp=48010,video=47998,control=47999,audio=48000)
    paths['client/initial-snapshot.json']['route']['endpoint']={'address':'127.0.0.2','base_port':47989,'ports':ports}
    paths['host/initial-snapshot.json']['route']['endpoint']={'address':'127.0.0.1','base_port':47989,'ports':ports}
    for row in media['client']['rows']:
        row['snapshot']['route']['endpoint']={'address':'127.0.0.2','base_port':47989,'ports':ports}
    for role,pid in (('host',1),('client',2)):
        media[role]['pid']=pid
        paths[f'{role}/closed-snapshot.json']={'phase':'closed','context':{'session_id':media[role]['session_id']}}
    for name,value in paths.items():write(root/name,value)
    for name,items in [('client/client-status.jsonl',[r['status'] for r in media['client']['rows']]),
                       ('client/input-events.jsonl',inputs['events']),('host/oreach-stream-events.jsonl',media['pipe'])]:
        (root/name).write_text(''.join(json.dumps(v)+'\n' for v in items),encoding='utf-8')
    (root/'host/oreach-stream-stdout.log').write_text(''.join('OREACH_STREAM_SESSION_V2 '+json.dumps(e)+'\n' for e in media['events']),encoding='utf-8')
    ack,_,_=capture_fixture(root/'client/ack')
    for role,pid in (('host',1),('client',2)):
        report=dict(status='role_completed_awaiting_pair_verification',role=role,source_sha='a'*40,
                    run_id='437',run_attempt='1',exit_code=0,skips=0,contract_sha=runner.CONTRACT,runtime_sha='b'*40,
                    ornova_profile_sha='c'*40,producer_sha256='d'*64,binaries={'engine':'e'*64},pid=pid,runtime_manifest_sha256='f'*64)
        if role=='client':report['ack_log']=ack.relative_to(root/role).as_posix()
        write(root/role/'runner.json',report)
    pair=dict(status='passed',source_sha='a'*40,run_id='437',run_attempt='1',auxiliary_cleanup='passed',cleanup_errors=[],
              topology='github-hosted-windows-same-machine-two-jvms-quic-loopback',identities={'host':'h'*64,'client':'c'*64},
              runtime_manifest_sha256='f'*64,os_window_pid=10,
              processes=dict(status='processes_completed',forced=[],cleanup_errors=[],processes={'host':dict(pid=1,exit_code=0),'client':dict(pid=2,exit_code=0)}))
    write(root/'pair.json',pair)
    reseal(root)


def reseal(root):
    for role in ('host','client'):
        path=root/role/'runner.json';report=json.loads(path.read_text(encoding='utf-8'))
        report['artifacts']={p.relative_to(root/role).as_posix():runner.digest(p) for p in (root/role).rglob('*') if p.is_file() and p.name!='runner.json'}
        write(path,report)
    (root/'SHA256SUMS').write_text(''.join(f'{runner.digest(p)}  {p.relative_to(root).as_posix()}\n' for p in sorted(root.rglob('*')) if p.is_file() and p.name!='SHA256SUMS'),encoding='utf-8')


class CombinedGateTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name);pair_fixture(self.root)
        # 文件模型的隔离环境不冒充 CI，也不启动实际运行入口。
        guard=patch.dict('os.environ',{'GITHUB_ACTIONS':'false'});guard.start();self.addCleanup(guard.stop)

    def verify(self):return verify_hosted_pair(self.root,'a'*40)

    def test_full_media_ack_and_input_file_gate(self):
        self.assertEqual(self.verify()['input']['status'],'passed')

    def test_missing_ack_still_fails_with_resealed_pair(self):
        next((self.root/'client/ack').glob('*.closed.json')).unlink();reseal(self.root)
        with self.assertRaises((ValueError,FileNotFoundError,KeyError)):self.verify()

    def test_missing_input_cannot_reuse_native_success(self):
        (self.root/'client/input-result.json').unlink();reseal(self.root)
        with self.assertRaises(FileNotFoundError):self.verify()

    def test_duplicate_jvm_and_same_endpoint_fail(self):
        pair=json.loads((self.root/'pair.json').read_text(encoding='utf-8'));pair['processes']['processes']['client']['pid']=1
        write(self.root/'pair.json',pair);reseal(self.root)
        with self.assertRaisesRegex(ValueError,'JVM'):self.verify()
        pair['processes']['processes']['client']['pid']=2;write(self.root/'pair.json',pair)
        host=json.loads((self.root/'host/initial-snapshot.json').read_text(encoding='utf-8'))
        host['route']['endpoint']['address']='127.0.0.2';write(self.root/'host/initial-snapshot.json',host);reseal(self.root)
        with self.assertRaisesRegex(ValueError,'端点冲突'):self.verify()

    def test_separate_address_cannot_hide_wrong_base_or_missing_channels(self):
        path=self.root/'host/initial-snapshot.json'
        original=json.loads(path.read_text(encoding='utf-8'))
        for kind in ('wrong_base','missing_port','wrong_address'):
            value=copy.deepcopy(original);endpoint=value['route']['endpoint']
            if kind=='wrong_base':endpoint['base_port']+=1
            elif kind=='missing_port':endpoint['ports'].pop('audio')
            else:endpoint['address']='127.0.0.3'
            write(path,value);reseal(self.root)
            with self.subTest(kind=kind),self.assertRaisesRegex(ValueError,'六通道端点'):self.verify()

    def test_cross_attempt_role_and_failed_cleanup_fail(self):
        report=json.loads((self.root/'client/runner.json').read_text(encoding='utf-8'));report['run_attempt']='2'
        write(self.root/'client/runner.json',report);reseal(self.root)
        with self.assertRaisesRegex(ValueError,'attempt'):self.verify()
        report['run_attempt']='1';write(self.root/'client/runner.json',report)
        pair=json.loads((self.root/'pair.json').read_text(encoding='utf-8'));pair['processes']['forced']=[10]
        write(self.root/'pair.json',pair);reseal(self.root)
        with self.assertRaisesRegex(ValueError,'强杀'):self.verify()


if __name__=='__main__':unittest.main()
