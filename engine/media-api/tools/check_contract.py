# SPDX-License-Identifier: AGPL-3.0-only
"""纯 Python 静态合同检查；不调用编译器、不改源码、不生成字节码。"""
import argparse
import copy
import ctypes
import json
from pathlib import Path
import runpy
import sys

sys.dont_write_bytecode=True
parser=argparse.ArgumentParser()
parser.add_argument('--dependency-path',help='已有 jsonschema 的目录；不自动安装依赖')
args=parser.parse_args()
if args.dependency_path: sys.path.insert(0,args.dependency_path)
from jsonschema import Draft202012Validator, FormatChecker

ROOT=Path(__file__).resolve().parents[1]
models=runpy.run_path(str(ROOT/'tools/generate_models.py'))
abi=runpy.run_path(str(ROOT/'tools/generate_abi.py'))
for generator in [models,abi]:
    for path,expected in generator['generate']().items():
        assert path.read_bytes()==expected.encode(), f'生成物漂移：{path}'
schema=json.loads((ROOT/'schema/media-v1.schema.json').read_text(encoding='utf-8'))
Draft202012Validator.check_schema(schema)
validator=Draft202012Validator(schema,format_checker=FormatChecker())
samples=json.loads((ROOT/'schema/examples.json').read_text(encoding='utf-8'))

def wrapped(ty,value): return {'schema_version':1,'type':ty,'value':value}
for sample in samples: validator.validate(wrapped(sample['type'],sample['value']))
by_name={s['name']:s for s in samples}
assert len(by_name)==len(samples)
for op in ['capabilities','host.prepare','client.start','input','snapshot','events','cancel','stop']:
    for direction in ['request','response']:
        assert any(s.get('operation')=='media.'+op and s.get('direction')==direction for s in samples),(op,direction)

rejected=0
def reject(name,change):
    global rejected
    sample=copy.deepcopy(by_name[name]);change(sample['value'])
    assert not validator.is_valid(wrapped(sample['type'],sample['value'])),f'无效输入被接受：{name}'
    rejected+=1
reject('client-start-request',lambda v:v.update(schema_version=2))
reject('client-start-request',lambda v:v.update(native_pointer=123))
reject('client-start-request',lambda v:v.update(surface_id=0))
reject('client-start-request',lambda v:v['offer'].update(role='client'))
reject('client-start-request',lambda v:v['offer']['app'].update(app_id=0))
reject('client-start-request',lambda v:v['offer'].update(server_certificate_sha256='bad'))
reject('pair-prepare',lambda v:v['payload']['request'].pop('client_certificate'))
reject('pair-armed',lambda v:v['payload'].update(server_certificate=''))
reject('input-request',lambda v:v.update(events=v['events']*4))
reject('input-request',lambda v:v['events'][1].update(x=1.1))
reject('input-request',lambda v:v['events'][5].update(virtual_key=256))
reject('input-request',lambda v:v['events'][7].update(text='a\0b'))
reject('input-request',lambda v:v['events'][8].update(rotation_degrees=361))
reject('snapshot-response',lambda v:v.pop('error'))
reject('tcp-route-header',lambda v:v.update(channel='video'))
reject('events-request',lambda v:v.update(max=65))

# 与生成器的手工对齐算法独立，用宿主 ctypes 计算字段偏移。
assert ctypes.sizeof(ctypes.c_void_p)==8
ctype={'u8':ctypes.c_uint8,'u16':ctypes.c_uint16,'u32':ctypes.c_uint32,
       'i32':ctypes.c_int32,'u64':ctypes.c_uint64}
structures={}
def convert(ty):
    if ty.startswith('*') or ty in abi['CALLBACKS']: return ctypes.c_void_p
    if ty.startswith('['):
        elem,count=ty[1:-1].split(';');return convert(elem)*int(count)
    return ctype[ty] if ty in ctype else structures[ty]
for name,fields in abi['STRUCTS'].items():
    structures[name]=type(name,(ctypes.Structure,),{'_fields_':[(n,convert(t)) for n,t in fields]})
    size,align,offsets=abi['layouts']()[name]
    assert ctypes.sizeof(structures[name])==size,(name,size)
    assert ctypes.alignment(structures[name])==align,(name,align)
    for field,expected in offsets.items(): assert getattr(structures[name],field).offset==expected,(name,field)
for name,expected in {'Bytes':24,'Buffer':32,'Context':32,'Error':56,'Endpoint':48,
                      'VideoFormat':40,'VideoFrame':104,'AudioFormat':40,'AudioPacket':80,
                      'Event':104,'Events':24,'VideoSink':64,'AudioSink':64,
                      'SecretStore':40,'PlatformRegistration':40,'PlatformBinding':40}.items():
    assert ctypes.sizeof(structures[name])==expected,(name,expected)

# schema引用不允许悬空，函数/常量无重复，全部文件保持LF且无尾随空白。
def refs(value):
    if isinstance(value,dict):
        for k,v in value.items():
            if k=='$ref': assert v.removeprefix('#/$defs/') in schema['$defs'],v
            refs(v)
    elif isinstance(value,list):
        for v in value: refs(v)
refs(schema)
names=[name for name,_,_ in abi['FUNCTIONS']]
assert len(names)==len(set(names))
files=[p for p in ROOT.rglob('*') if p.is_file() and '__pycache__' not in p.parts and p.suffix != '.pyc']
files.extend([ROOT.parent/'native/include/oreach_media_v1.h',ROOT.parent.parent/'contracts/media-v1.md'])
for path in files:
    raw=path.read_bytes()
    assert b'\r' not in raw and not raw.startswith(b'\xef\xbb\xbf'),str(path)
    assert all(line.rstrip()==line for line in raw.splitlines()),str(path)
print(json.dumps({'result':'passed','schema_examples':len(samples),'invalid_cases_rejected':rejected,
                  'abi_structures':len(structures),'abi_functions':len(names),'files_checked':len(files)},ensure_ascii=False))
