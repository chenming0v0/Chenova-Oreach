# SPDX-License-Identifier: AGPL-3.0-only
"""云端真实 Sunshine 协议测试；要求包内 Sunshine、可捕获桌面和系统音频设备。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import socket
import ssl
import subprocess
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from native_client import Client, NativeError, configuration

def active_output():
    """受控 Windows Sunshine 按 GDI 输出名核对实际采集的显示；返回首个接入桌面的活动输出。"""
    import ctypes
    from ctypes import wintypes
    class DisplayDevice(ctypes.Structure):
        _fields_ = [('cb', wintypes.DWORD), ('DeviceName', wintypes.WCHAR * 32), ('DeviceString', wintypes.WCHAR * 128),
                    ('StateFlags', wintypes.DWORD), ('DeviceID', wintypes.WCHAR * 128), ('DeviceKey', wintypes.WCHAR * 128)]
    device = DisplayDevice(cb=ctypes.sizeof(DisplayDevice))
    index = 0
    while ctypes.windll.user32.EnumDisplayDevicesW(None, index, ctypes.byref(device), 0):
        # 与 engine/host/windows 的枚举条件一致：已接入桌面且不是镜像驱动。
        if device.StateFlags & 0x1 and not device.StateFlags & 0x8:
            return device.DeviceName
        index += 1
    raise RuntimeError('没有接入桌面的活动显示输出')

class Sunshine:
    def __init__(self, binary, directory, base):
        self.directory, self.base = directory, base
        directory.mkdir(parents=True, exist_ok=False)
        self.cert, self.key = directory / 'host.pem', directory / 'host-key.pem'
        self.apps = directory / 'apps.json'
        self.apps.write_text(json.dumps({'env': {}, 'apps': [{'name': 'Desktop', 'image-path': ''}]}), encoding='utf-8')
        self.config = directory / 'sunshine.conf'
        self.config.write_text('\n'.join([
            f'port = {base}', 'address_family = ipv4', 'bind_address = 127.0.0.1', 'upnp = disabled',
            'encoder = software', 'hevc_mode = 0', 'av1_mode = 0', 'min_log_level = 2',
            f'apps = {self.apps.as_posix()}', f'cert = {self.cert.as_posix()}', f'pkey = {self.key.as_posix()}',
            f'file_state = {(directory / "state.json").as_posix()}', f'log_path = {(directory / "host.log").as_posix()}',
            # 受控 Windows 构建的编码探测要求配置给出实际输出名，缺省时全部模式被拒绝、launch 返回 503。
            *([f'output_name = {active_output()}'] if os.name == 'nt' else []),
        ])+'\n', encoding='utf-8')
        self.binary, self.process, self.prompt, self.reader = binary, None, threading.Event(), None
    def start(self):
        self.prompt.clear()
        self.process = subprocess.Popen([str(self.binary), str(self.config), '-0'], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, cwd=self.binary.parent, bufsize=0)
        def reader():
            tail = b''
            # 不保存原始HTTP日志；只识别不带换行的PIN提示。
            while True:
                ch = self.process.stdout.read(1)
                if not ch:
                    break
                tail = (tail+ch)[-64:]
                if tail.endswith(b'Please insert pin: '):
                    self.prompt.set()
        self.reader = threading.Thread(target=reader, daemon=True)
        self.reader.start()
        until = time.monotonic()+30
        while time.monotonic() < until:
            if self.process.poll() is not None:
                raise RuntimeError(f'Sunshine启动失败: {self.process.returncode}')
            try:
                with socket.create_connection(('127.0.0.1', self.base), timeout=.2):
                    if self.cert.exists():
                        return
            except OSError:
                pass
            time.sleep(.1)
        raise TimeoutError('Sunshine未实际监听')
    def fingerprint(self):
        der = ssl.PEM_cert_to_DER_cert(self.cert.read_text())
        return hashlib.sha256(der).hexdigest()
    def pin(self, value):
        if not self.prompt.wait(10):
            raise TimeoutError('真实host没有产生PIN提示')
        self.process.stdin.write((value+'\n').encode())
        self.process.stdin.flush()
        self.prompt.clear()
    def stop(self):
        if self.process and self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(10)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(5)
        if self.reader:
            self.reader.join(5)
            if self.reader.is_alive():
                raise RuntimeError('Sunshine日志读取线程未退出')

class StalledRtsp:
    """仅用于取消验证：真实launch后临时占用RTSP端口，不回应握手。"""
    def __init__(self, port):
        self.listener = socket.socket()
        self.listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.listener.bind(('127.0.0.1', port))
        self.listener.listen()
        self.listener.settimeout(.1)
        self.stop_flag = threading.Event()
        self.connections = []
        def accept():
            while not self.stop_flag.is_set():
                try:
                    conn, _ = self.listener.accept()
                    self.connections.append(conn)
                except socket.timeout:
                    continue
        self.thread = threading.Thread(target=accept)
        self.thread.start()
    def close(self):
        self.stop_flag.set()
        self.thread.join(2)
        self.listener.close()
        for conn in self.connections:
            conn.close()

def expected(code, call):
    try:
        call()
    except NativeError as e:
        if e.code != code:
            raise
        return {'code': e.code, 'stage': e.stage, 'upstream': e.upstream}
    raise AssertionError(f'期望失败{code}，实际成功')

def pair(client, host, client_pin='3141', host_pin='3141', attempt='attempt'):
    with ThreadPoolExecutor(max_workers=1) as pool:
        pending = pool.submit(client.pair, client_pin, attempt)
        host.pin(host_pin)
        return pending.result(timeout=35)

def run(a):
    output = a.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    evidence = {'schema': 1, 'kind': 'protocol-real-sunshine', 'presented_frames': 0, 'checks': {}}
    host = Sunshine(a.sunshine.resolve(), output/'private-host', a.base)
    store = {'gamestream/v1/local/client_unique_id': b'a183fae159bd0123'}
    client = None
    try:
        host.start()
        config = configuration(a.base, host.fingerprint())
        client = Client(a.library, store)
        client.configure(config)
        evidence['checks']['wrong_pin'] = expected(-16, lambda: pair(client, host, host_pin='2718', attempt='wrong-pin'))
        assert 'gamestream/v1/test-peer/server_certificate_der' not in store
        client.close()
        host.stop()
        host.start()
        client = Client(a.library, store)
        client.configure(config)
        pair(client, host, attempt='correct-pin')
        assert hashlib.sha256(store['gamestream/v1/test-peer/server_certificate_der']).hexdigest() == config['offer']['server_certificate_sha256']
        evidence['checks']['verified_certificate_persisted'] = True
        client.close()
        # 新建原生对象、同一安全存储恢复；此时不需要PIN提示。
        client = Client(a.library, store, output/'received.h264')
        client.configure(config)
        client.pair('0000', 'restore')
        client.launch()
        client.call('start', client.handle)
        if not client.frame_ready.wait(10):
            raise AssertionError('连接成功但没有实际H264访问单元')
        until = time.monotonic()+a.seconds
        client.input([{'kind': 'mouse_relative', 'dx': 1, 'dy': 1}, {'kind': 'key', 'virtual_key': 0x10, 'action': 'down', 'modifiers': 1, 'extended': False, 'non_normalized': False}, {'kind': 'key', 'virtual_key': 0x10, 'action': 'up', 'modifiers': 0, 'extended': False, 'non_normalized': False}, {'kind': 'release_all'}])
        client.call('request_idr', client.handle)
        second = Client(a.library)
        try:
            evidence['checks']['second_stream_busy'] = expected(-4, lambda: second.configure(config))
        finally:
            second.close()
        while time.monotonic()<until:
            time.sleep(.1)
        client.close()
        assert len(client.video_frames)>=30, '真实视频帧不足'
        assert client.audio_packets>0, '未收到真实Opus包'
        assert any(f['key'] for f in client.video_frames), '没有IDR访问单元'
        assert not any(e['kind']==6 for e in client.events_log), '协议层冒充呈现'
        evidence['frames'] = client.video_frames
        evidence['audio_packets'] = client.audio_packets
        evidence['events'] = client.events_log
        # 对收到的真实码流调用云端ffprobe验证可解析；不把它视为平台呈现。
        probe = subprocess.run([str(a.ffprobe), '-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=codec_name,width,height', '-of', 'json', str(output/'received.h264')], check=True, capture_output=True, text=True)
        parsed = json.loads(probe.stdout)
        assert parsed['streams'][0]['codec_name']=='h264'
        evidence['decoded_stream_probe'] = parsed
        host.stop()
        host.start()
        client = Client(a.library, store)
        client.configure(config)
        client.pair('0000', 'cancel-start')
        client.launch()
        host.stop()
        stall = StalledRtsp(a.base+21)
        try:
            with ThreadPoolExecutor(max_workers=1) as pool:
                pending = pool.submit(client.call, 'start', client.handle)
                time.sleep(.25)
                started = time.monotonic()
                client.call('interrupt', client.handle)
                evidence['checks']['interrupt_start'] = expected(-22, lambda: pending.result(timeout=3))
                evidence['checks']['interrupt_start']['elapsed_ms'] = (time.monotonic()-started)*1000
        finally:
            stall.close()
        client.close()
        host.start()
        client = Client(a.library, store)
        client.configure(config)
        client.pair('0000', 'reconnect')
        client.launch()
        client.call('start', client.handle)
        assert client.frame_ready.wait(10)
        client.close()
        evidence['checks']['reconnect'] = True
        host.stop()
        # host重新生成实际证书；offer跟随新指纹，但安全存储旧DER必须阻止静默换证。
        host.cert.rename(host.cert.with_suffix('.previous.pem'))
        host.key.rename(host.key.with_suffix('.previous.pem'))
        host.start()
        changed = configuration(a.base, host.fingerprint())
        assert changed['offer']['server_certificate_sha256'] != config['offer']['server_certificate_sha256']
        client = Client(a.library, store)
        client.configure(config)
        evidence['checks']['tls_changed_certificate'] = expected(-19, lambda: client.pair('0000', 'changed-tls-cert'))
        client.close()
        client = Client(a.library, store)
        client.configure(changed)
        evidence['checks']['changed_certificate'] = expected(-19, lambda: client.pair('0000', 'changed-cert'))
        client.close()
    finally:
        if client and client.handle:
            client.close()
        host.stop()
    # private-host和内存store包含测试身份，不作为公开CI证据归档。
    (output/'evidence.json').write_text(json.dumps(evidence, indent=2)+'\n', encoding='utf-8')
    return evidence

if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--library', type=Path, required=True)
    p.add_argument('--sunshine', type=Path, required=True)
    p.add_argument('--ffprobe', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--base', type=int, default=47989)
    p.add_argument('--seconds', type=int, default=5)
    args = p.parse_args()
    if os.environ.get('CI', '').lower() not in ('true', '1'):
        p.error('此测试仅供云端CI执行')
    run(args)
