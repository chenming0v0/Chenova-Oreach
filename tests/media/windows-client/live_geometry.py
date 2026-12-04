# SPDX-License-Identifier: AGPL-3.0-only
"""完整 live 的窗口和文字几何；只读原始 BMP，OCR 仍独立决定通过。"""
import ctypes as C
from ctypes import wintypes as W
import math
from pathlib import Path
import struct

SCHEMA = 'windows-live-readable-v1'
MIN_EM_PIXELS = 36
MIN_ENCODED_EM_PIXELS = 32
MIN_X_HEIGHT = 18


def float32(value):
    return struct.unpack('<f', struct.pack('<f', value))[0]


def viewport(source_width, source_height, width, height):
    """复现固定 StreamUtils 的 float 运算、向上取整和居中规则。"""
    h = math.ceil(float32(float32(width * source_height) / source_width))
    w = math.ceil(float32(float32(height * source_width) / source_height))
    if h > height:
        return {'left': (width - w) // 2, 'top': 0, 'width': w, 'height': height}
    return {'left': 0, 'top': (height - h) // 2, 'width': width, 'height': h}


def transform(desktop, stream, surface):
    width, height = desktop['width'], desktop['height']
    sw, sh = stream['width'], stream['height']
    scalar = min(float32(sw / width), float32(sh / height))
    # 固定 Sunshine 软件捕获先截断输出尺寸，再对留黑偏移取整数。
    cw, ch = int(float32(width * scalar)), int(float32(height * scalar))
    capture = dict(left=(sw - cw) // 2, top=(sh - ch) // 2, width=cw, height=ch)
    video = viewport(sw, sh, surface['width'], surface['height'])
    sx, sy = video['width'] / sw, video['height'] / sh
    return dict(capture_scale=ch / height, capture=capture, viewport=video,
                scale_x=cw / width * sx, scale_y=ch / height * sy,
                offset_x=video['left'] + capture['left'] * sx,
                offset_y=video['top'] + capture['top'] * sy)


def readable_layout(snapshot, stream):
    area = snapshot['work_area']
    width, height = area['right'] - area['left'], area['bottom'] - area['top']
    target_height = max(272, math.ceil(height * .37))
    target = dict(left=area['left'] + 12, top=area['top'] + 12,
                  width=width - 24, height=target_height)
    renderer = dict(left=target['left'], top=target['top'] + target_height + 12,
                    width=width - 24, height=height - target_height - 36, borderless=True)
    if width < 940 or height < 676 or renderer['height'] < 340:
        raise ValueError('实测工作区不足以容纳可读文字和真实 renderer')
    mapping = transform(snapshot['screen_pixels'], stream, renderer)
    font = math.ceil(max(MIN_EM_PIXELS / mapping['scale_y'],
                         MIN_ENCODED_EM_PIXELS / mapping['capture_scale']))
    return dict(target_window=target, renderer_window=renderer,
                simultaneously_visible=True, font_em_pixels=font, schema=SCHEMA)


def window_client(user, hwnd):
    """客户区坐标来自当前 HWND，避免把外框当作实际呈现面积。"""
    user.GetClientRect.argtypes = [W.HWND, C.POINTER(W.RECT)]
    user.GetClientRect.restype = W.BOOL
    user.ClientToScreen.argtypes = [W.HWND, C.POINTER(W.POINT)]
    user.ClientToScreen.restype = W.BOOL
    rect, origin = W.RECT(), W.POINT()
    if not user.GetClientRect(hwnd, C.byref(rect)) or not user.ClientToScreen(hwnd, C.byref(origin)):
        raise RuntimeError('无法读取真实窗口客户区')
    return dict(left=origin.x, top=origin.y, width=rect.right - rect.left, height=rect.bottom - rect.top)


def center(rect):
    return rect['left'] + rect['width'] // 2, rect['top'] + rect['height'] // 2


def visible_client(user, hwnd, snapshot, root_at, pixel_at):
    rect = window_client(user, hwnd)
    area = snapshot['work_area']
    if (rect['width'] <= 0 or rect['height'] <= 0 or rect['left'] < area['left']
            or rect['top'] < area['top'] or rect['left'] + rect['width'] > area['right']
            or rect['top'] + rect['height'] > area['bottom']):
        raise ValueError('实际客户区超出可见工作区')
    x, y = center(rect)
    if root_at(x, y) != int(hwnd):
        raise RuntimeError('实际客户区采样点被其他窗口遮挡')
    return dict(client=rect, pixel=dict(x=x, y=y, colorref=pixel_at(x, y)))


def inspect_bmp(path):
    """仅检查未加工读回的 BI_RGB 头和像素长度，不转换图像。"""
    data = path.read_bytes()
    if len(data) < 54 or data[:2] != b'BM':
        raise ValueError('真实读回不是完整 BMP')
    declared, offset = struct.unpack_from('<I4xI', data, 2)
    dib, width, height, planes, bits, compression = struct.unpack_from('<IiiHHI', data, 14)
    stride = ((width * bits + 31) // 32) * 4
    if (dib != 40 or width <= 0 or height == 0 or planes != 1 or bits not in (24, 32)
            or compression != 0 or offset < 54 or declared != len(data)
            or offset + stride * abs(height) != len(data)):
        raise ValueError('真实读回 BMP 格式或像素长度不符')
    return dict(width=width, height=abs(height), bits_per_pixel=bits,
                compression=compression, size=len(data))


def text_readback(source, target, regions, margin=8, scale=2):
    """裁出已呈现文字的联合区域并双线性放大，供 OCR 只读该区域。

    同机 loopback 的读回图会包含 renderer 自身的递归镜像，整页 OCR 的版面分析
    会把小副本和真实文字混在一起；这里仍使用同一份压缩后像素，只去掉无关区域。
    """
    data = Path(source).read_bytes()
    inspect_bmp(Path(source))
    _, offset = struct.unpack_from('<I4xI', data, 2)
    _, width, height, _, bits, _ = struct.unpack_from('<IiiHHI', data, 14)
    stride = ((width * bits + 31) // 32) * 4
    step = bits // 8
    top_down = height < 0
    height = abs(height)
    left = max(0, int(min(r['left'] for r in regions.values())) - margin)
    top = max(0, int(min(r['top'] for r in regions.values())) - margin)
    right = min(width, math.ceil(max(r['left'] + r['width'] for r in regions.values())) + margin)
    bottom = min(height, math.ceil(max(r['top'] + r['height'] for r in regions.values())) + margin)
    if right <= left or bottom <= top:
        raise ValueError('文字区域超出真实读回 BMP')

    def sample(x, y):
        row = y if top_down else height - 1 - y
        base = offset + row * stride + x * step
        return data[base], data[base + 1], data[base + 2]

    out_width, out_height = (right - left) * scale, (bottom - top) * scale
    rows = []
    for oy in range(out_height):
        fy = top + (oy + .5) / scale - .5
        y0 = max(top, min(bottom - 1, int(math.floor(fy))))
        y1 = min(bottom - 1, y0 + 1)
        wy = max(0., min(1., fy - y0))
        row = bytearray()
        for ox in range(out_width):
            fx = left + (ox + .5) / scale - .5
            x0 = max(left, min(right - 1, int(math.floor(fx))))
            x1 = min(right - 1, x0 + 1)
            wx = max(0., min(1., fx - x0))
            c00, c01, c10, c11 = sample(x0, y0), sample(x1, y0), sample(x0, y1), sample(x1, y1)
            row += bytes(int(round((c00[i] * (1 - wx) + c10[i] * wx) * (1 - wy)
                                   + (c01[i] * (1 - wx) + c11[i] * wx) * wy)) for i in range(3))
        row += bytes((4 - len(row) % 4) % 4)
        rows.append(bytes(row))
    pixels = b''.join(reversed(rows))
    info = struct.pack('<IiiHHIIiiII', 40, out_width, out_height, 1, 24, 0, len(pixels), 0, 0, 0, 0)
    Path(target).write_bytes(struct.pack('<2sIHHI', b'BM', 54 + len(pixels), 0, 0, 54) + info + pixels)
    written = inspect_bmp(Path(target))
    if (written['width'], written['height']) != (out_width, out_height):
        raise ValueError('裁出的文字读回尺寸不符')
    return written


def text_geometry(observed, desktop, stream, surface):
    """核实完整字符串容纳和缩放下限；不据此生成任何识别文本。"""
    mapping = transform(desktop, stream, surface)
    font = observed['presentation']
    em = font['font_em_pixels']
    x_height = font['x_height']
    if (em * mapping['capture_scale'] < MIN_ENCODED_EM_PIXELS
            or em * mapping['scale_y'] < MIN_EM_PIXELS
            or x_height * mapping['scale_y'] < MIN_X_HEIGHT):
        raise ValueError('实际字体经捕获和呈现后低于文字像素下限')
    regions = {}
    for name in ('nonce', 'input'):
        region = font[name]
        rect = region['client']
        # EDIT 的左右内边距与首字符位置由真实控件报告；完整字符串必须同时可见。
        if (not 0 <= region['first_char_x'] <= rect['width']
                or region['first_char_x'] + region['text_width'] + region['right_margin'] > rect['width']
                or region['line_height'] > rect['height'] or region['text_width'] <= 0):
            raise ValueError('完整文字被控件裁切或水平滚动：' + name)
        if (rect['left'] < 0 or rect['top'] < 0 or rect['left'] + rect['width'] > desktop['width']
                or rect['top'] + rect['height'] > desktop['height']):
            raise ValueError('文字控件超出实际捕获桌面：' + name)
        regions[name] = dict(
            left=mapping['offset_x'] + rect['left'] * mapping['scale_x'],
            top=mapping['offset_y'] + rect['top'] * mapping['scale_y'],
            width=rect['width'] * mapping['scale_x'], height=rect['height'] * mapping['scale_y'],
            text_width=region['text_width'] * mapping['scale_x'])
    return dict(schema=SCHEMA, mapping=mapping, regions=regions,
                encoded_em_pixels=em * mapping['capture_scale'],
                presented_em_pixels=em * mapping['scale_y'],
                presented_x_height=x_height * mapping['scale_y'],
                surface=dict(surface), observation=observed)


def capture_geometry(user, target, renderer, observed, snapshot, stream, root_at, pixel_at):
    """实际 runner 使用的截图前观察，mock 也从同一入口验证。"""
    target_state = visible_client(user, target, snapshot, root_at, pixel_at)
    render_state = visible_client(user, renderer, snapshot, root_at, pixel_at)
    a, b = target_state['client'], render_state['client']
    if not (a['left'] + a['width'] <= b['left'] or b['left'] + b['width'] <= a['left']
            or a['top'] + a['height'] <= b['top'] or b['top'] + b['height'] <= a['top']):
        raise ValueError('实际目标与 renderer 客户区重叠')

    for name in ('nonce', 'input'):
        rect = observed['presentation'][name]['client']
        for x, y in (center(rect), (rect['left'] + 1, rect['top'] + 1),
                     (rect['left'] + rect['width'] - 2, rect['top'] + rect['height'] - 2)):
            if root_at(x, y) != int(target):
                raise RuntimeError('真实文字区域被遮挡：' + name)
    return dict(target=target_state, renderer=render_state,
                **text_geometry(observed, snapshot['screen_pixels'], stream, b))


def verify_readback(path, geometry):
    bitmap = inspect_bmp(path)
    if any(bitmap[key] != geometry['surface'][key] for key in ('width', 'height')):
        raise ValueError('原始 BMP 尺寸与实际 renderer 客户区不一致')
    return bitmap
