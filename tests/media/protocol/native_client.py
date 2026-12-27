# SPDX-License-Identifier: AGPL-3.0-only
"""直接消费冻结 C ABI 的协议 harness，测试 sink 仅复制压缩数据，不报告解码/呈现。"""
import ctypes as C
import hashlib
import json
import threading

U32, U64, I32, PTR = C.c_uint32, C.c_uint64, C.c_int32, C.c_void_p
class Header(C.Structure):
    def __init__(self, **kw):
        super().__init__()
        self.abi_version, self.struct_size = 1, C.sizeof(type(self))
        for k, v in kw.items():
            setattr(self, k, v)

def struct(name, fields):
    return type(name, (Header,), {'_fields_': [('abi_version', U32), ('struct_size', U32)] + fields})
Bytes = struct('Bytes', [('data', PTR), ('len', U64)])
Buffer = struct('Buffer', [('data', PTR), ('capacity', U64), ('written', U64)])
Context = struct('Context', [('media_id', U64), ('wire_media_id', U64), ('generation', U64)])
Error = struct('Error', [('code', I32), ('stage', U32), ('upstream_code', I32), ('has_upstream_code', U32), ('detail', Buffer)])
VideoFormat = struct('VideoFormat', [(n, U32) for n in ['codec', 'width', 'height', 'fps', 'bit_depth', 'hdr', 'colorspace', 'reserved']])
VideoFrame = struct('VideoFrame', [('context', Context), ('bytes', Bytes)] + [(n, U64) for n in ['frame_index', 'pts_us', 'receive_monotonic_us', 'enqueue_monotonic_us']] + [('flags', U32), ('colorspace', U32)])
AudioFormat = struct('AudioFormat', [(n, U32) for n in ['sample_rate', 'channels', 'streams', 'coupled_streams', 'samples_per_frame', 'channel_mask']] + [('mapping', C.c_uint8 * 8)])
AudioPacket = struct('AudioPacket', [('context', Context), ('bytes', Bytes), ('sequence', U64), ('receive_monotonic_us', U64)])
Event = struct('Event', [('context', Context), ('kind', U32), ('status', I32)] + [(n, U64) for n in ['frame_index', 'pts_us', 'monotonic_us', 'value']] + [('payload', Bytes)])
EVENT = C.CFUNCTYPE(None, PTR, C.POINTER(Event))
READ = C.CFUNCTYPE(I32, PTR, C.POINTER(Bytes), C.POINTER(Buffer), C.POINTER(Error))
WRITE = C.CFUNCTYPE(I32, PTR, C.POINTER(Bytes), C.POINTER(Bytes), C.POINTER(Error))
REMOVE = C.CFUNCTYPE(I32, PTR, C.POINTER(Bytes), C.POINTER(Error))
SIMPLE = C.CFUNCTYPE(I32, PTR, C.POINTER(Error))
STOP = C.CFUNCTYPE(None, PTR)
VSETUP = C.CFUNCTYPE(I32, PTR, C.POINTER(VideoFormat), C.POINTER(Error))
VSUBMIT = C.CFUNCTYPE(I32, PTR, C.POINTER(VideoFrame), C.POINTER(Error))
ASETUP = C.CFUNCTYPE(I32, PTR, C.POINTER(AudioFormat), C.POINTER(Error))
ASUBMIT = C.CFUNCTYPE(I32, PTR, C.POINTER(AudioPacket), C.POINTER(Error))
Events = struct('Events', [('userdata', PTR), ('on_event', EVENT)])
Secrets = struct('Secrets', [('userdata', PTR), ('read', READ), ('write', WRITE), ('remove', REMOVE)])
VideoSink = struct('VideoSink', [('userdata', PTR), ('setup', VSETUP), ('start', SIMPLE), ('submit', VSUBMIT), ('stop', STOP), ('cleanup', SIMPLE), ('capabilities', U32), ('reserved', U32)])
AudioSink = struct('AudioSink', [('userdata', PTR), ('setup', ASETUP), ('start', SIMPLE), ('submit', ASUBMIT), ('stop', STOP), ('cleanup', SIMPLE), ('capabilities', U32), ('reserved', U32)])

def take(b):
    return C.string_at(b.data, b.len) if b.len else b''

def data(value):
    raw = C.create_string_buffer(value)
    return raw, Bytes(data=C.cast(raw, PTR), len=len(value))

def configuration(base=47989, fingerprint='0' * 64):
    input_caps = dict.fromkeys(['relative_mouse', 'absolute_mouse', 'mouse_buttons', 'scroll', 'raw_keyboard', 'text', 'touch', 'tap', 'drag', 'global_back', 'global_home'], True)
    input_caps['requires_accessibility'] = False
    offer = {'schema_version': 1, 'media_id': 7, 'session_id': 'protocol-harness', 'generation': 2, 'role': 'host', 'protocol': 'gamestream', 'base_port': base, 'server_certificate_sha256': fingerprint,
             'app': {'app_id': None, 'app_name': 'Desktop'},
             'display': {'display_id': 'test', 'name': 'Desktop', 'x': 0, 'y': 0, 'width': 1280, 'height': 720, 'rotation_degrees': 0, 'scale_milli': 1000, 'virtual_display': False, 'input_mappable': True},
             'codecs': [{'codec': 'h264', 'max_width': 4096, 'max_height': 4096, 'max_fps': 60, 'bit_depths': [8], 'hdr': False, 'hardware': False, 'implementation': 'sunshine-software'}], 'input': input_caps,
             'audio': {'playback': False, 'system_capture': True, 'modes': ['muted', 'stereo'], 'sample_rates': [48000]}}
    return {'schema_version': 1, 'context': {'media_id': 9, 'wire_media_id': 7, 'session_id': 'protocol-harness', 'generation': 2},
            'endpoint': {'schema_version': 1, 'address': '127.0.0.1', 'base_port': base, 'ports': dict(zip(['http', 'https', 'rtsp', 'video', 'control', 'audio'], [base, base-5, base+21, base+9, base+10, base+11]))},
            'offer': offer, 'options': {'width': 1280, 'height': 720, 'fps': 30, 'bitrate_kbps': 5000, 'codec': 'h264', 'bit_depth': 8, 'hdr': False, 'audio': 'stereo', 'packet_size': 1024},
            'client_unique_id': 'a183fae159bd0123', 'secret_namespace': 'gamestream/v1/test-peer/'}

class NativeError(RuntimeError):
    def __init__(self, rc, stage, upstream, detail):
        self.code, self.stage, self.upstream = rc, stage, upstream
        super().__init__(f'native status={rc}, stage={stage}, upstream={upstream}: {detail}')

class Client:
    def __init__(self, library, store=None, video_path=None):
        self.lib = C.CDLL(str(library))
        self.store = store if store is not None else {'gamestream/v1/local/client_unique_id': b'a183fae159bd0123'}
        self.handle = 0
        self.events_log, self.video_frames, self.audio_packets, self.failures = [], [], 0, []
        self.lock, self.frame_ready = threading.Lock(), threading.Event()
        self.video_file = open(video_path, 'wb') if video_path else None
        self.callbacks = []
        def wrap(typ, fn):
            def safe(*args):
                try:
                    return fn(*args)
                except BaseException as error:
                    self.failures.append(str(error))
                    return -27 if typ not in (EVENT, STOP) else None
            cb = typ(safe)
            self.callbacks.append(cb)
            return cb
        def event(_, ptr):
            e = ptr.contents
            self.events_log.append({'kind': e.kind, 'status': e.status, 'payload': take(e.payload).decode('utf-8')})
        def read(_, key, out, error):
            v = self.store.get(take(key.contents).decode())
            if v is None:
                return -28
            out.contents.written = len(v)
            if out.contents.capacity < len(v):
                return -1
            C.memmove(out.contents.data, v, len(v))
            return 0
        def write(_, key, value, error):
            self.store[take(key.contents).decode()] = take(value.contents)
            return 0
        def remove(_, key, error):
            self.store.pop(take(key.contents).decode(), None)
            return 0
        def video(_, ptr, error):
            f = ptr.contents
            blob = take(f.bytes)
            if not blob or not (blob.startswith(b'\x00\x00\x00\x01') or blob.startswith(b'\x00\x00\x01')):
                raise AssertionError('H264访问单元必须包含Annex-B起始码')
            with self.lock:
                self.video_frames.append({'index': f.frame_index, 'pts_us': f.pts_us, 'bytes': len(blob), 'sha256': hashlib.sha256(blob).hexdigest(), 'key': bool(f.flags & 1)})
                if self.video_file:
                    self.video_file.write(blob)
            self.frame_ready.set()
            return 0
        def audio(_, ptr, error):
            if not take(ptr.contents.bytes):
                raise AssertionError('Opus包为空')
            self.audio_packets += 1
            return 0
        self.events = Events(on_event=wrap(EVENT, event))
        self.secrets = Secrets(read=wrap(READ, read), write=wrap(WRITE, write), remove=wrap(REMOVE, remove))
        self.video = VideoSink(setup=wrap(VSETUP, lambda *_: 0), start=wrap(SIMPLE, lambda *_: 0), submit=wrap(VSUBMIT, video), stop=wrap(STOP, lambda *_: None), cleanup=wrap(SIMPLE, lambda *_: 0))
        self.audio = AudioSink(setup=wrap(ASETUP, lambda *_: 0), start=wrap(SIMPLE, lambda *_: 0), submit=wrap(ASUBMIT, audio), stop=wrap(STOP, lambda *_: None), cleanup=wrap(SIMPLE, lambda *_: 0))
        ep = C.POINTER(Error)
        signatures = {'create': [C.POINTER(Events), C.POINTER(Secrets), C.POINTER(U64), ep], 'configure': [U64, C.POINTER(Bytes), C.POINTER(VideoSink), C.POINTER(AudioSink), ep], 'certificate': [U64, C.POINTER(Buffer), ep], 'authenticate': [U64, C.POINTER(Bytes), ep], 'launch': [U64, C.POINTER(Bytes), ep], 'list_apps': [U64, C.POINTER(Buffer), ep], 'input': [U64, C.POINTER(Bytes), C.POINTER(U32), ep]}
        for name in ['start', 'interrupt', 'request_idr', 'stop', 'destroy']:
            signatures[name] = [U64, ep]
        self.functions = {}
        for name, args in signatures.items():
            f = getattr(self.lib, f'oreach_media_client_{name}_v1')
            f.argtypes, f.restype = args, I32
            self.functions[name] = f
        h = U64()
        self.call('create', C.byref(self.events), C.byref(self.secrets), C.byref(h))
        self.handle = h.value
    def call(self, name, *args, allowed=()):
        detail = C.create_string_buffer(2048)
        error = Error(detail=Buffer(data=C.cast(detail, PTR), capacity=2048))
        rc = self.functions[name](*args, C.byref(error))
        if rc and rc not in allowed:
            raise NativeError(rc, error.stage, error.upstream_code if error.has_upstream_code else None, detail.raw[:min(error.detail.written, 2048)].decode('utf-8'))
        return rc
    def configure(self, value):
        raw, b = data(json.dumps(value).encode())
        self.call('configure', self.handle, C.byref(b), C.byref(self.video), C.byref(self.audio))
    def certificate(self):
        raw = C.create_string_buffer(16384)
        out = Buffer(data=C.cast(raw, PTR), capacity=len(raw))
        self.call('certificate', self.handle, C.byref(out))
        return raw.raw[:out.written].decode('ascii')
    def authenticate(self, certificate, attempt='connect', generation=2):
        self.json_call('authenticate', {'schema_version': 1, 'attempt': {'media_id': 9, 'generation': generation, 'attempt_id': attempt},
                       'client_unique_id': 'a183fae159bd0123', 'server_certificate': certificate})
    def json_call(self, name, value):
        raw, b = data(json.dumps(value).encode())
        return self.call(name, self.handle, C.byref(b))
    def list_apps(self):
        b = Buffer()
        self.call('list_apps', self.handle, C.byref(b), allowed=(-1,))
        raw = C.create_string_buffer(b.written)
        b.data, b.capacity = C.cast(raw, PTR), len(raw)
        self.call('list_apps', self.handle, C.byref(b))
        return json.loads(raw.raw[:b.written])['apps']
    def launch(self):
        apps = [a for a in self.list_apps() if a['app_name'] == 'Desktop']
        if len(apps) != 1:
            raise AssertionError('真实applist必须唯一包含Desktop')
        self.json_call('launch', {'schema_version': 1, 'app': apps[0], 'resume': False})
    def input(self, events):
        raw, b = data(json.dumps({'schema_version': 1, 'media_id': 9, 'generation': 2, 'events': events}).encode())
        count = U32()
        self.call('input', self.handle, C.byref(b), C.byref(count))
        if count.value != len(events):
            raise AssertionError('整批accepted_count不一致')
    def close(self):
        if self.handle:
            self.call('interrupt', self.handle)
            self.call('stop', self.handle)
            self.call('destroy', self.handle)
            self.handle = 0
        if self.video_file:
            self.video_file.close()
            self.video_file = None
        if self.failures:
            raise AssertionError(self.failures)
