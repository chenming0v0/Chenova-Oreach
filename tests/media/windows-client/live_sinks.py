# SPDX-License-Identifier: AGPL-3.0-only
"""云端 ctypes 消费真实 Windows sink；公共布局来自任务51测试工具。"""
import ctypes as C
from ctypes import wintypes as W
import os
import queue
import uuid
import threading
import time
from live_auto_evidence import Collector, context_value, fingerprint
from native_client import Bytes, Context, Error, Events, VideoSink, AudioSink, U32, U64, I32, PTR, EVENT, struct, data

Binding = struct('Binding', [('kind', U32), ('reserved', U32), ('native_object', PTR), ('java_vm', PTR), ('java_global_ref', PTR)])


class NativeWindow:
    def __init__(self, rect=None):
        self.rect = rect or {'left': 900, 'top': 60, 'width': 1280, 'height': 800}
        self.messages = queue.Queue()
        self.thread = threading.Thread(target=self._run)
        self.thread.start()
        result = self.messages.get(timeout=10)
        if isinstance(result, Exception):
            raise result
        self.hwnd = result

    def _run(self):
        user = C.WinDLL('user32', use_last_error=True)
        kernel = C.WinDLL('kernel32', use_last_error=True)
        callback_type = C.WINFUNCTYPE(C.c_ssize_t, W.HWND, W.UINT, W.WPARAM, W.LPARAM)
        class Class(C.Structure):
            _fields_ = [('style', W.UINT), ('proc', callback_type), ('class_extra', C.c_int), ('window_extra', C.c_int),
                        ('instance', W.HINSTANCE), ('icon', W.HICON), ('cursor', W.HANDLE), ('background', W.HBRUSH), ('menu', W.LPCWSTR), ('name', W.LPCWSTR)]
        user.DefWindowProcW.argtypes = [W.HWND, W.UINT, W.WPARAM, W.LPARAM]
        user.DefWindowProcW.restype = C.c_ssize_t
        user.CreateWindowExW.argtypes = [W.DWORD, W.LPCWSTR, W.LPCWSTR, W.DWORD, C.c_int, C.c_int, C.c_int, C.c_int, W.HWND, W.HMENU, W.HINSTANCE, PTR]
        user.CreateWindowExW.restype = W.HWND
        kernel.GetModuleHandleW.argtypes = [W.LPCWSTR]
        kernel.GetModuleHandleW.restype = W.HINSTANCE
        @callback_type
        def proc(hwnd, message, wparam, lparam):
            if message == 2:
                user.PostQuitMessage(0)
                return 0
            return user.DefWindowProcW(hwnd, message, wparam, lparam)
        cls = Class(proc=proc, instance=kernel.GetModuleHandleW(None), name='OreachLiveRenderer')
        user.RegisterClassW(C.byref(cls))
        # 仅完整 live 显式要求无装饰客户区；其他调用保留既有外框尺寸语义。
        style = 0x90000000 if self.rect.get('borderless') else 0x10CF0000
        hwnd = user.CreateWindowExW(0, cls.name, 'Oreach live renderer', style,
                                    self.rect['left'], self.rect['top'], self.rect['width'],
                                    self.rect['height'], None, None, cls.instance, None)
        if not hwnd:
            self.messages.put(RuntimeError('无法创建云端交互呈现窗口'))
            return
        self.messages.put(hwnd)
        msg = W.MSG()
        while user.GetMessageW(C.byref(msg), None, 0, 0) > 0:
            user.TranslateMessage(C.byref(msg))
            user.DispatchMessageW(C.byref(msg))

    def close(self):
        user = C.WinDLL('user32')
        user.PostMessageW.argtypes = [W.HWND, W.UINT, W.WPARAM, W.LPARAM]
        user.PostMessageW(self.hwnd, 0x10, 0, 0)
        self.thread.join(10)
        if self.thread.is_alive():
            raise RuntimeError('呈现 HWND 线程未回收')
        user.IsWindow.argtypes = [W.HWND]
        alive = bool(user.IsWindow(self.hwnd))
        if alive:
            raise RuntimeError('呈现 HWND 仍然存活')
        return {'thread_joined': True, 'hwnd_alive': alive}


class LiveSinks:
    def __init__(self, library, client, output, *, round_number, config, provenance, window_rect=None):
        self.library = C.CDLL(str(library))
        self.client, self.output = client, output
        self.window = NativeWindow(window_rect)
        self.window_closed = False
        self.trace = output / f'live-auto-{round_number}.jsonl'
        context = Context(**{key: config['context'][key] for key in ('media_id', 'wire_media_id', 'generation')})
        self.binding = dict(round=round_number, binding_id=uuid.uuid4().hex, context=context_value(context),
                            session_id=config['context']['session_id'], process_id=os.getpid(),
                            client_handle=int(client.handle), hwnd=int(self.window.hwnd),
                            provenance_sha256=fingerprint(provenance))
        self.collector = Collector(self.binding)
        self.started = None
        @EVENT
        def on_event(_, pointer):
            try:
                self.collector.event(pointer.contents)
            except Exception as failure:
                with self.collector.lock:
                    self.collector.errors.append(str(failure))
                    self.collector.mark('callback_failed', error=str(failure))
        self.callback = on_event
        self.events = Events(on_event=on_event)
        binding = Binding(kind=1, native_object=self.window.hwnd)
        self.video, self.audio = VideoSink(), AudioSink()
        self.handle = U64()
        create = self.library.oreach_media_windows_sinks_create_v1
        create.argtypes = [C.POINTER(Binding), C.POINTER(Context), C.POINTER(Events), C.POINTER(U64), C.POINTER(VideoSink), C.POINTER(AudioSink), C.POINTER(Error)]
        create.restype = I32
        options = self.library.oreach_windows_sinks_options_v1
        options.argtypes = [U64, U32, U32, U32, PTR, PTR, C.POINTER(Error)]
        options.restype = I32
        self.library.oreach_media_windows_sinks_destroy_v1.argtypes = [U64, C.POINTER(Error)]
        self.library.oreach_media_windows_sinks_destroy_v1.restype = I32
        self.library.oreach_windows_sinks_set_volume_v1.argtypes = [U64, U64, U32, C.POINTER(Error)]
        self.library.oreach_windows_sinks_set_volume_v1.restype = I32
        self.library.oreach_windows_sinks_readback_v1.argtypes = [U64, C.POINTER(Bytes), C.POINTER(Error)]
        self.library.oreach_windows_sinks_readback_v1.restype = I32
        try:
            rc = create(C.byref(binding), C.byref(context), C.byref(self.events), C.byref(self.handle), C.byref(self.video), C.byref(self.audio), None)
            self.binding['sink_handle'] = self.handle.value
            self.collector.mark('created', binding=dict(self.binding), rc=int(rc))
            self._check(rc)
            # hardware=1 映射上游 VDS_AUTO，初始音量随后与正式装配一致置0。
            arguments = dict(sink_handle=self.handle.value, hardware=1, muted=int(config['options']['audio'] == 'muted'),
                             native_input=0, input_callback=None, userdata=None)
            self._call('options', arguments, lambda: options(*arguments.values(), None))
            self.set_volume(0)
            client.video, client.audio = self.video, self.audio
        except Exception as error:
            self.collector.mark('create_failed', error=str(error))
            try:
                # cloud_audio 子类此时尚未完成初始化，直接回收本层资源。
                self._close_native()
            finally:
                self.save_evidence()
            raise

    @staticmethod
    def _check(rc):
        if rc:
            raise RuntimeError(f'Windows sink ABI failed: {rc}')

    def _call(self, kind, arguments, call):
        # 先保存调用起点，避免恢复音量后并发音频回调早于调用记录。
        row = self.collector.mark(kind, arguments=arguments)
        rc = call()
        with self.collector.lock:
            row.update(rc=int(rc), returned_monotonic_ns=time.monotonic_ns())
        self._check(rc)

    def set_volume(self, percent):
        context = self.binding['context']
        arguments = dict(media_id=context['media_id'], generation=context['generation'], percent=percent)
        self._call('volume', arguments,
                   lambda: self.library.oreach_windows_sinks_set_volume_v1(*arguments.values(), None))

    @property
    def first(self):
        with self.collector.lock:
            return None if self.collector.first_ns is None else self.collector.first_ns / 1e9

    @property
    def played(self):
        with self.collector.lock:
            return self.collector.played

    def start_client(self):
        row = self.collector.mark('client_start', client_handle=int(self.client.handle))
        self.started = row['observed_monotonic_ns'] / 1e9
        self._check(self.client.call('start', self.client.handle))
        self.collector.mark('client_started', rc=0)

    def close_client(self):
        if not self.client.handle:
            return
        self.collector.mark('client_close', client_handle=int(self.client.handle))
        try:
            self.client.close()
        except Exception as error:
            self.collector.mark('client_close_failed', error=str(error))
            raise
        self.collector.mark('client_closed', client_handle_after=int(self.client.handle))

    def poll(self):
        with self.collector.lock:
            if self.collector.errors:
                raise RuntimeError(self.collector.errors)
            pending = self.collector.idr_pending
            self.collector.idr_pending = False
        if pending:
            self.client.call('request_idr', self.client.handle)

    def readback(self, path):
        raw, b = data(str(path.resolve()).encode('utf-8'))
        self._check(self.library.oreach_windows_sinks_readback_v1(self.handle, C.byref(b), None))

    def save_evidence(self):
        self.collector.save(self.trace)

    def close(self):
        self._close_native()

    def _close_native(self):
        # client.close 完成 stop/cleanup 后调用；失败保留窗口。
        try:
            if self.handle.value:
                handle = self.handle.value
                rc = self.library.oreach_media_windows_sinks_destroy_v1(self.handle, None)
                self.collector.mark('destroyed', sink_handle=handle, rc=int(rc))
                self._check(rc)
                self.handle.value = 0
            if not self.window_closed:
                self.collector.mark('window_closed', **self.window.close())
                self.window_closed = True
                time.sleep(.1)
                self.collector.mark('quiescent')
        finally:
            self.save_evidence()
