# SPDX-License-Identifier: AGPL-3.0-only
"""验证真实云端交互桌面并按工作区大小安排互不遮挡的窗口。"""
import ctypes as C
import os
from ctypes import wintypes as W


class Rect(C.Structure):
    _fields_ = [('left', C.c_long), ('top', C.c_long),
                ('right', C.c_long), ('bottom', C.c_long)]


def hosted_windows():
    return (os.name == 'nt' and os.environ.get('GITHUB_ACTIONS') == 'true'
            and os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted'
            and os.environ.get('RUNNER_OS') == 'Windows'
            and os.environ.get('RUNNER_ARCH') == 'X64'
            and os.environ.get('GITHUB_REPOSITORY') == 'chenming0v0/Chenova-Oreach'
            and os.environ.get('COMPUTERNAME', '').lower() != 'hei1491')


def desktop_snapshot():
    if not hosted_windows():
        raise RuntimeError('桌面验收只允许 GitHub-hosted Windows x64 runner')
    user = C.WinDLL('user32', use_last_error=True)
    gdi = C.WinDLL('gdi32', use_last_error=True)
    kernel = C.WinDLL('kernel32', use_last_error=True)
    user.SetProcessDPIAware()
    user.OpenInputDesktop.argtypes = [W.DWORD, W.BOOL, W.DWORD]
    user.OpenInputDesktop.restype = W.HANDLE
    user.CloseDesktop.argtypes = [W.HANDLE]
    desktop = user.OpenInputDesktop(0, False, 1)
    if not desktop:
        raise OSError(C.get_last_error(), 'OpenInputDesktop 无可用交互桌面')
    user.CloseDesktop(desktop)

    bounds = Rect()
    user.SystemParametersInfoW.argtypes = [W.UINT, W.UINT, C.POINTER(Rect), W.UINT]
    if not user.SystemParametersInfoW(0x0030, 0, C.byref(bounds), 0):
        raise OSError(C.get_last_error(), 'SystemParametersInfo(SPI_GETWORKAREA) 失败')
    metrics = (user.GetSystemMetrics(0), user.GetSystemMetrics(1))
    session_id = W.DWORD()
    kernel.ProcessIdToSessionId.argtypes = [W.DWORD, C.POINTER(W.DWORD)]
    if not kernel.ProcessIdToSessionId(kernel.GetCurrentProcessId(), C.byref(session_id)):
        raise OSError(C.get_last_error(), 'ProcessIdToSessionId 失败')

    user.GetDC.argtypes = [W.HWND]
    user.GetDC.restype = W.HDC
    user.ReleaseDC.argtypes = [W.HWND, W.HDC]
    gdi.GetPixel.argtypes = [W.HDC, C.c_int, C.c_int]
    gdi.GetPixel.restype = C.c_uint
    dc = user.GetDC(None)
    if not dc:
        raise OSError(C.get_last_error(), '无法打开桌面像素上下文')
    try:
        point = ((bounds.left + bounds.right) // 2, (bounds.top + bounds.bottom) // 2)
        pixel = gdi.GetPixel(dc, *point)
        if pixel == 0xFFFFFFFF:
            raise OSError(C.get_last_error(), 'GetPixel 无法读取当前桌面')
    finally:
        user.ReleaseDC(None, dc)

    work_width = bounds.right - bounds.left
    work_height = bounds.bottom - bounds.top
    if metrics[0] < 940 or metrics[1] < 700 or work_width < 940 or work_height < 676:
        raise RuntimeError(f'桌面不足以同时显示真实目标与 renderer：metrics={metrics}, workarea={work_width}x{work_height}')
    return {
        'screen_pixels': {'width': metrics[0], 'height': metrics[1]},
        'work_area': {'left': bounds.left, 'top': bounds.top,
                      'right': bounds.right, 'bottom': bounds.bottom},
        'session_id': session_id.value,
        'user_interactive': session_id.value != 0,
        'input_desktop_opened': True,
        'desktop_pixel_probe': {'x': point[0], 'y': point[1], 'colorref': int(pixel)},
    }


def window_layout(snapshot):
    area = snapshot['work_area']
    left, top, right, bottom = (area[k] for k in ('left', 'top', 'right', 'bottom'))
    width, height = right - left, bottom - top
    margin, gap = 12, 12
    target = {'left': left + margin, 'top': top + margin,
              'width': 740, 'height': 300}
    render_top = target['top'] + target['height'] + gap
    render = {'left': left + margin, 'top': render_top,
              'width': min(800, width - 2 * margin),
              'height': min(420, bottom - render_top - margin)}
    if width < 940 or height < 676 or render['width'] < 640 or render['height'] < 340:
        raise RuntimeError(f'实测工作区无法容纳目标窗口和 renderer：{width}x{height}')
    for rect in (target, render):
        if (rect['left'] < left or rect['top'] < top
                or rect['left'] + rect['width'] > right
                or rect['top'] + rect['height'] > bottom):
            raise RuntimeError('窗口布局超出实测工作区')
    if not (target['top'] + target['height'] <= render['top']
            or render['top'] + render['height'] <= target['top']):
        raise RuntimeError('目标窗口与 renderer 矩形重叠')
    return {'target_window': target, 'renderer_window': render,
            'simultaneously_visible': True}


def place_window(hwnd, rect):
    user = C.WinDLL('user32', use_last_error=True)
    user.SetWindowPos.argtypes = [W.HWND, W.HWND, C.c_int, C.c_int, C.c_int,
                                  C.c_int, W.UINT]
    user.SetWindowPos.restype = W.BOOL
    if not user.SetWindowPos(hwnd, None, rect['left'], rect['top'],
                             rect['width'], rect['height'], 0x0040):
        raise OSError(C.get_last_error(), 'SetWindowPos 无法布置真实测试窗口')
    user.IsWindowVisible.argtypes = [W.HWND]
    if not user.IsWindowVisible(hwnd):
        raise RuntimeError('真实测试窗口未显示')
    actual = Rect()
    user.GetWindowRect.argtypes = [W.HWND, C.POINTER(Rect)]
    if not user.GetWindowRect(hwnd, C.byref(actual)):
        raise OSError(C.get_last_error(), '无法读取真实测试窗口矩形')
    return {'left': actual.left, 'top': actual.top,
            'right': actual.right, 'bottom': actual.bottom}


def window_root_at(x, y):
    user = C.WinDLL('user32', use_last_error=True)
    class Point(C.Structure):
        _fields_ = [('x', C.c_long), ('y', C.c_long)]
    user.WindowFromPoint.argtypes = [Point]
    user.WindowFromPoint.restype = W.HWND
    user.GetAncestor.argtypes = [W.HWND, W.UINT]
    user.GetAncestor.restype = W.HWND
    child = user.WindowFromPoint(Point(x, y))
    return int(user.GetAncestor(child, 2) or child) if child else 0


def read_desktop_pixel(x, y):
    user = C.WinDLL('user32', use_last_error=True)
    gdi = C.WinDLL('gdi32', use_last_error=True)
    user.GetDC.argtypes = [W.HWND]
    user.GetDC.restype = W.HDC
    user.ReleaseDC.argtypes = [W.HWND, W.HDC]
    gdi.GetPixel.argtypes = [W.HDC, C.c_int, C.c_int]
    gdi.GetPixel.restype = C.c_uint
    dc = user.GetDC(None)
    if not dc:
        raise OSError(C.get_last_error(), '无法打开桌面像素上下文')
    try:
        pixel = gdi.GetPixel(dc, x, y)
        if pixel == 0xFFFFFFFF:
            raise OSError(C.get_last_error(), '真实测试窗口像素读取失败')
        return int(pixel)
    finally:
        user.ReleaseDC(None, dc)
