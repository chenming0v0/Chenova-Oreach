# SPDX-License-Identifier: AGPL-3.0-only
"""云端 ctypes 消费真实 Windows sink；公共布局来自任务51测试工具。"""
import ctypes as C
from ctypes import wintypes as W
import json
import queue
import threading
import time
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
        hwnd = user.CreateWindowExW(0, cls.name, 'Oreach live renderer', 0x10CF0000,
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


class LiveSinks:
    def __init__(self, library, client, output, muted=False, window_rect=None):
        self.library = C.CDLL(str(library))
        self.client, self.output = client, output
        self.window = NativeWindow(window_rect)
        self.presented = []
        self.played, self.errors, self.idr_pending = 0, [], False
        self.started = time.monotonic()
        self.first = None
        self.statistics = {}
        @EVENT
        def on_event(_, pointer):
            try:
                e = pointer.contents
                if e.kind == 6:
                    if self.first is None:
                        self.first = time.monotonic()
                    self.presented.append((e.frame_index, e.pts_us))
                elif e.kind == 7:
                    self.played = e.value
                elif e.kind == 11:
                    self.idr_pending = True
                elif e.kind == 8:
                    self.statistics = json.loads(C.string_at(e.payload.data, e.payload.len))
                elif e.kind == 9:
                    self.errors.append(C.string_at(e.payload.data, e.payload.len).decode())
            except Exception as failure:
                self.errors.append(str(failure))
        self.callback = on_event
        self.events = Events(on_event=on_event)
        binding = Binding(kind=1, native_object=self.window.hwnd)
        context = Context(media_id=9, wire_media_id=7, generation=2)
        self.video, self.audio = VideoSink(), AudioSink()
        self.handle = U64()
        create = self.library.oreach_media_windows_sinks_create_v1
        create.argtypes = [C.POINTER(Binding), C.POINTER(Context), C.POINTER(Events), C.POINTER(U64), C.POINTER(VideoSink), C.POINTER(AudioSink), C.POINTER(Error)]
        create.restype = I32
        self._check(create(C.byref(binding), C.byref(context), C.byref(self.events), C.byref(self.handle), C.byref(self.video), C.byref(self.audio), None))
        options = self.library.oreach_windows_sinks_options_v1
        options.argtypes = [U64, U32, U32, U32, PTR, PTR, C.POINTER(Error)]
        options.restype = I32
        self._check(options(self.handle, 0, int(muted), 0, None, None, None))
        self.library.oreach_media_windows_sinks_destroy_v1.argtypes = [U64, C.POINTER(Error)]
        self.library.oreach_media_windows_sinks_destroy_v1.restype = I32
        self.library.oreach_windows_sinks_readback_v1.argtypes = [U64, C.POINTER(Bytes), C.POINTER(Error)]
        self.library.oreach_windows_sinks_readback_v1.restype = I32
        client.video, client.audio = self.video, self.audio

    @staticmethod
    def _check(rc):
        if rc:
            raise RuntimeError(f'Windows sink ABI failed: {rc}')

    def poll(self):
        if self.errors:
            raise RuntimeError(self.errors)
        if self.idr_pending:
            self.idr_pending = False
            self.client.call('request_idr', self.client.handle)

    def readback(self, path):
        raw, b = data(str(path.resolve()).encode('utf-8'))
        self._check(self.library.oreach_windows_sinks_readback_v1(self.handle, C.byref(b), None))

    def close(self):
        # client.close 完成 stop/cleanup 后调用；失败保留窗口。
        self._check(self.library.oreach_media_windows_sinks_destroy_v1(self.handle, None))
        self.handle.value = 0
        self.window.close()
