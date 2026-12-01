# SPDX-License-Identifier: AGPL-3.0-only
"""原型 SVG 的静态转换器；运行时只解析真正的 pathData。"""
from __future__ import annotations

import argparse
from decimal import Decimal as D
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'scripts/ui/prototype-assets/icons.js'
OUTPUT = ROOT / 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/theme/PrototypeGlyphData.kt'
NUMBER = r'[-+]?(?:\d*\.\d+|\d+\.?\d*)(?:[eE][-+]?\d+)?'
ARITY = dict(M=2, L=2, H=1, V=1, C=6, S=4, Q=4, T=2, A=7, Z=0)


def number(value: str | D) -> str:
    d = D(value)
    if not d.is_finite():
        raise ValueError('坐标必须有限')
    return format(d.normalize(), 'f')


def validate_path(data: str) -> None:
    tokens = re.findall(r'[a-zA-Z]|' + NUMBER, data)
    rest = re.sub(r'[a-zA-Z]|' + NUMBER + r'|[\s,]', '', data)
    if rest or not tokens or tokens[0] not in ('M', 'm'):
        raise ValueError('不是有效 pathData')
    i = 0
    while i < len(tokens):
        command = tokens[i].upper()
        if command not in ARITY:
            raise ValueError('未知路径命令')
        i += 1
        start = i
        while i < len(tokens) and not tokens[i].isalpha():
            number(tokens[i])
            i += 1
        count = i - start
        width = ARITY[command]
        if (width == 0 and count) or (width and (not count or count % width)):
            raise ValueError('路径参数数量错误')
        if command == 'A':
            for j in range(start, i, 7):
                if D(tokens[j]) < 0 or D(tokens[j + 1]) < 0 or tokens[j + 3] not in ('0', '1') or tokens[j + 4] not in ('0', '1'):
                    raise ValueError('圆弧参数错误')


def server_fragment() -> str:
    # 原型 SRV 的三个纯几何公式；脚本摘要由来源账本锁定。
    def panel(y: str, h: str) -> str:
        return f'M83.3 {y}h46.9a4.3 4.3 0 0 1 4.3 4.3v{D(h)-D("8.6"):.1f}a4.3 4.3 0 0 1-4.3 4.3H83.3a4.3 4.3 0 0 1-4.3-4.3V{D(y)+D("4.3"):.1f}a4.3 4.3 0 0 1 4.3-4.3z'
    def slots(y: str) -> str:
        return ''.join(f'M{x} {y}a2.8 2.8 0 0 1 2.8 2.8v9.2a2.8 2.8 0 0 1-5.6 0v-9.2a2.8 2.8 0 0 1 2.8-2.8z' for x in ('87.9', '95.1', '102.3'))
    def led(y: str) -> str:
        return f'M115.5 {y}a4.8 4.8 0 1 0 9.6 0a4.8 4.8 0 1 0-9.6 0z'
    data = panel('52.5', '25.5') + slots('57.7') + led('65.3') + panel('83.5', '25.2') + slots('88.5') + led('95.9')
    return f'<path fill="currentColor" stroke="none" fill-rule="evenodd" transform="translate(3.11 3) scale(.3203) translate(-79 -52.5)" d="{data}"/>'


def extract_icons(source: str) -> dict[str, str]:
    body = source.split('const P = {', 1)[1].split('\n  };', 1)[0]
    found = re.findall(r"^\s*(?:'([^']+)'|([\w-]+)):\s*'([^']*)',?\s*$", body, re.M)
    result = {a or b: xml for a, b, xml in found}
    if len(result) != 72 or 'srv: SRV,' not in body:
        raise ValueError('原型图标集合发生变化，请审阅转换器')
    result['srv'] = server_fragment()
    return result


def shape_path(element: ET.Element) -> str:
    attrs = element.attrib
    common = {'fill', 'stroke', 'fill-rule', 'transform'}
    allowed = {'path': {'d'}, 'rect': {'x', 'y', 'width', 'height', 'rx', 'ry'}, 'circle': {'cx', 'cy', 'r'}}
    if element.tag not in allowed or set(attrs) - common - allowed[element.tag] or len(element):
        raise ValueError('不支持的 SVG 元素或属性，必须显式迁移')
    if element.tag == 'path':
        data = attrs['d']
        validate_path(data)
        return data
    def v(key: str, default: str = '0') -> D:
        return D(number(attrs.get(key, default)))
    if element.tag == 'circle':
        x, y, r = v('cx'), v('cy'), v('r')
        if r <= 0:
            raise ValueError('半径必须大于零')
        return f'M{number(x+r)} {number(y)}A{number(r)} {number(r)} 0 1 0 {number(x-r)} {number(y)}A{number(r)} {number(r)} 0 1 0 {number(x+r)} {number(y)}Z'
    x, y, w, h = v('x'), v('y'), v('width'), v('height')
    rx = v('rx', attrs.get('ry', '0'))
    ry = v('ry', attrs.get('rx', '0'))
    if min(w, h) <= 0 or min(rx, ry) < 0:
        raise ValueError('矩形尺寸或圆角非法')
    rx, ry = min(rx, w/2), min(ry, h/2)
    n = number
    if rx == 0 or ry == 0:
        return f'M{n(x)} {n(y)}H{n(x+w)}V{n(y+h)}H{n(x)}Z'
    return (f'M{n(x+rx)} {n(y)}H{n(x+w-rx)}A{n(rx)} {n(ry)} 0 0 1 {n(x+w)} {n(y+ry)}'
            f'V{n(y+h-ry)}A{n(rx)} {n(ry)} 0 0 1 {n(x+w-rx)} {n(y+h)}'
            f'H{n(x+rx)}A{n(rx)} {n(ry)} 0 0 1 {n(x)} {n(y+h-ry)}'
            f'V{n(y+ry)}A{n(rx)} {n(ry)} 0 0 1 {n(x+rx)} {n(y)}Z')


def convert(fragment: str) -> list[dict]:
    root = ET.fromstring('<svg>' + fragment + '</svg>')
    parts = []
    for e in root:
        data = shape_path(e)
        validate_path(data)
        fill, stroke = e.get('fill', 'none'), e.get('stroke', 'currentColor')
        rule = e.get('fill-rule', 'nonzero')
        if fill not in ('none', 'currentColor') or stroke not in ('none', 'currentColor') or rule not in ('nonzero', 'evenodd'):
            raise ValueError('未实现的着色或填充规则')
        transform = e.get('transform', '')
        scale, tx, ty = '1', '0', '0'
        if transform:
            if transform != 'translate(3.11 3) scale(.3203) translate(-79 -52.5)':
                raise ValueError('未实现的 SVG 变换')
            scale, tx, ty = '0.3203', number(D('3.11')-D('79')*D('.3203')), number(D('3')-D('52.5')*D('.3203'))
        parts.append(dict(data=data, fill=fill == 'currentColor', stroke=stroke == 'currentColor', evenOdd=rule == 'evenodd', scale=scale, tx=tx, ty=ty))
    if not parts:
        raise ValueError('图标不能为空')
    return parts


def kotlin_source(icons: dict[str, str]) -> str:
    lines = ['// SPDX-License-Identifier: AGPL-3.0-only', '// 由 scripts/ui/prototype_glyphs.py 生成；几何来源为已锁定的原型 icons.js。', 'package io.github.chenming0v0.oreach.ui.theme', '', 'internal val prototypeGlyphPaths: Map<String, List<PrototypeGlyphPath>> = mapOf(']
    for name, xml in sorted(icons.items()):
        lines.append(f'    "{name}" to listOf(')
        for part in convert(xml):
            flags = ', '.join(f'{key} = {str(part[key]).lower()}' for key in ('fill', 'stroke', 'evenOdd'))
            transform = ', '.join(f'{key} = {part[key]}f' for key in ('scale', 'tx', 'ty'))
            lines.append(f'        PrototypeGlyphPath({json.dumps(part["data"])}, {flags}, {transform}),')
        lines.append('    ),')
    return '\n'.join(lines + [')', ''])


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--write', action='store_true')
    args = parser.parse_args()
    manifest = json.loads((SOURCE.parent/'manifest.json').read_text(encoding='utf-8'))
    assert hashlib.sha256(SOURCE.read_bytes()).hexdigest() == manifest['sources']['icons.js'], '原型源码摘要不符'
    icons = extract_icons(SOURCE.read_text(encoding='utf-8'))
    expected = kotlin_source(icons)
    if args.write:
        OUTPUT.write_text(expected, encoding='utf-8', newline='\n')
    else:
        assert OUTPUT.read_bytes() == expected.encode('utf-8'), '图标数据和原型不同步'
    print(f'{len(icons)} icons, {sum(len(convert(x)) for x in icons.values())} paths; geometry generated/verified')


if __name__ == '__main__':
    main()
