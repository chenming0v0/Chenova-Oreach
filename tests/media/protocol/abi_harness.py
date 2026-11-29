# SPDX-License-Identifier: AGPL-3.0-only
import argparse
import ctypes as C
import json
from native_client import Client, NativeError, configuration, Bytes, Buffer, Context, Error, Event, VideoFrame, AudioPacket, VideoSink, AudioSink, Secrets, Events

def expect(code, action):
    try:
        action()
    except NativeError as e:
        assert e.code == code, (e.code, code)
    else:
        raise AssertionError(f'期望状态{code}，实际成功')

def run(library):
    types = [(Bytes,24), (Buffer,32), (Context,32), (Error,56), (Event,104), (VideoFrame,104), (AudioPacket,80), (VideoSink,64), (AudioSink,64), (Secrets,40), (Events,24)]
    layout = {}
    for typ, size in types:
        assert C.sizeof(typ) == size
        layout[typ.__name__] = {'size': size, 'align': C.alignment(typ), 'offsets': {name: getattr(typ, name).offset for name, _ in typ._fields_}}
    a, b = Client(library), Client(library)
    try:
        expect(-8, lambda: a.call('start', a.handle))
        bad = configuration()
        bad['endpoint']['ports']['https'] += 1
        expect(-2, lambda: a.configure(bad))
        a.configure(configuration())
        expect(-4, lambda: b.configure(configuration()))
        expect(-4, lambda: a.call('destroy', a.handle))
        expect(-8, lambda: a.call('request_idr', a.handle))
        a.call('interrupt', a.handle)
        a.call('stop', a.handle)
        a.call('stop', a.handle)
        b.configure(configuration())
        b.call('stop', b.handle)
        old = a.handle
        a.call('destroy', old)
        a.handle = 0
        expect(-7, lambda: a.call('interrupt', old))
    finally:
        a.close()
        b.close()
    assert not any(e['kind'] == 6 for e in a.events_log + b.events_log)
    return {'abi': layout, 'checks': ['invalid-order', 'invalid-route', 'busy', 'active-destroy', 'interrupt', 'idempotent-stop', 'slot-reuse', 'stale-handle', 'no-fake-present']}

if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--library', required=True)
    p.add_argument('--output')
    a = p.parse_args()
    result = json.dumps(run(a.library), indent=2)
    if a.output:
        from pathlib import Path
        Path(a.output).write_text(result+'\n', encoding='utf-8')
    print(result)
