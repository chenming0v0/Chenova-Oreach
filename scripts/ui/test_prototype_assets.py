# SPDX-License-Identifier: AGPL-3.0-only
"""F 组源码与原型的离线检查；不编译、不执行应用或媒体。"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re
import struct
import unittest
import xml.etree.ElementTree as ET

import prototype_glyphs as g

ROOT = g.ROOT
UI = ROOT / 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui'
MANIFEST = json.loads((g.SOURCE.parent / 'manifest.json').read_text(encoding='utf-8'))
ICONS = g.extract_icons(g.SOURCE.read_text(encoding='utf-8'))


class GlyphGeometry(unittest.TestCase):
    def test_all_73_shapes_and_path_data(self):
        self.assertEqual(73, len(ICONS))
        self.assertEqual(g.OUTPUT.read_bytes(), g.kotlin_source(ICONS).encode('utf-8'))
        count = 0
        for name, fragment in ICONS.items():
            elements = list(ET.fromstring('<svg>' + fragment + '</svg>'))
            parts = g.convert(fragment)
            self.assertEqual(len(elements), len(parts), name)
            for e, p in zip(elements, parts):
                count += 1
                self.assertNotIn('<', p['data'], name)
                g.validate_path(p['data'])
                self.assertEqual(e.get('fill', 'none') == 'currentColor', p['fill'], name)
                self.assertEqual(e.get('stroke', 'currentColor') == 'currentColor', p['stroke'], name)
                self.assertEqual(e.get('fill-rule', 'nonzero') == 'evenodd', p['evenOdd'], name)
                if e.tag == 'path':
                    self.assertEqual(e.attrib['d'], p['data'], name)
                elif e.tag == 'rect':
                    rounded = float(e.get('rx', e.get('ry', '0'))) > 0
                    self.assertEqual(4 if rounded else 0, p['data'].count('A'), name)
                else:
                    self.assertEqual(2, p['data'].count('A'), name)
        self.assertEqual(134, count)

    def test_original_xml_is_rejected_as_path(self):
        for name, xml in ICONS.items():
            with self.subTest(name=name), self.assertRaises(ValueError):
                g.validate_path(xml)

    def test_rounded_rectangle_exact_edges_and_clamped_radii(self):
        value = g.convert('<rect x="2" y="4.5" width="13" height="10" rx="1.8"/>')[0]['data']
        self.assertEqual('M3.8 4.5H13.2A1.8 1.8 0 0 1 15 6.3V12.7A1.8 1.8 0 0 1 13.2 14.5H3.8A1.8 1.8 0 0 1 2 12.7V6.3A1.8 1.8 0 0 1 3.8 4.5Z', value)
        value = g.convert('<rect x="1" y="2" width="6" height="4" rx="20" ry="30"/>')[0]['data']
        self.assertEqual(4, value.count('A3 2'))
        self.assertTrue(value.startswith('M4 2H4'))
        self.assertEqual('M1 2H7V6H1Z', g.convert('<rect x="1" y="2" width="6" height="4"/>')[0]['data'])

    def test_circle_exact_center_radius_and_closed_contour(self):
        self.assertEqual('M16 8A4 4 0 1 0 8 8A4 4 0 1 0 16 8Z', g.convert('<circle cx="12" cy="8" r="4"/>')[0]['data'])

    def test_mixed_fill_and_stroke_regressions(self):
        for name, flags in [('win', [True]), ('more', [True, True, True]), ('sliders', [False, False, True, True]), ('pip', [False, True]), ('play', [False, False])]:
            self.assertEqual(flags, [p['fill'] for p in g.convert(ICONS[name])], name)
            self.assertEqual([not f for f in flags], [p['stroke'] for p in g.convert(ICONS[name])], name)

    def test_server_transform_and_holes(self):
        part = g.convert(ICONS['srv'])[0]
        self.assertTrue(part['fill'])
        self.assertFalse(part['stroke'])
        self.assertTrue(part['evenOdd'])
        self.assertAlmostEqual(3.11, 79 * float(part['scale']) + float(part['tx']))
        self.assertAlmostEqual(3, 52.5 * float(part['scale']) + float(part['ty']))
        self.assertEqual(10, part['data'].count('M'))
        self.assertLess(134.5 * float(part['scale']) + float(part['tx']), 24)
        self.assertLess(108.7 * float(part['scale']) + float(part['ty']), 24)

    def test_negative_geometry_fixtures(self):
        invalid = [
            '<svg/>', '<rect width="-1" height="4"/>', '<circle r="0"/>', '<circle r="NaN"/>',
            '<path d="M1 2L3"/>', '<path d="M0 0A3 3 0 2 1 4 5"/>',
            '<path d="M0 0R4 4"/>', '<path d="M0 0L1 1" fill="red"/>',
            '<path d="M0 0L1 1" fill-rule="wrong"/>', '<path d="M0 0L1 1" transform="rotate(45)"/>',
            '<path d="M0 0L1 1" stroke-width="7"/>', '<rect width="4" height="4" rx="-1"/>',
            '<g><circle r="3"/></g>', '<path d="M1 2L3 4"',
        ]
        for fragment in invalid:
            with self.subTest(fragment=fragment), self.assertRaises((ValueError, ET.ParseError)):
                g.convert(fragment)


class ResourceAndApi(unittest.TestCase):
    def test_all_source_snapshots_and_asset_hashes(self):
        for name, sha in MANIFEST['sources'].items():
            self.assertEqual(sha, hashlib.sha256((g.SOURCE.parent/name).read_bytes()).hexdigest(), name)
        expected = [(2161, 3840), (3840, 2161), (2880, 2880), (128, 128)]
        for item, dimensions in zip(MANIFEST['assets'], expected):
            raw = (ROOT/item['resource']).read_bytes()
            self.assertEqual(item['sha256'], hashlib.sha256(raw).hexdigest())
            self.assertEqual(item['bytes'], len(raw))
            self.assertEqual(b'\x89PNG\r\n\x1a\n', raw[:8])
            self.assertEqual(dimensions, struct.unpack('>II', raw[16:24]))

    def test_three_public_icon_apis_delegate_to_shared_geometry(self):
        for path, function, argument in [('phone/PhoneComponents.kt', 'PhoneIcon', 'stroke'), ('desktop/DesktopIcons.kt', 'DIcon', 'stroke'), ('session/Glyphs.kt', 'Glyph', 'strokeWidth')]:
            source = (UI/path).read_text(encoding='utf-8')
            self.assertIn('fun ' + function + '(', source)
            self.assertIn(f'PrototypeGlyph(name, size, tint, {argument}', source)
            self.assertNotIn('parsePathString', source)
        known = set(ICONS) | {'android'}
        for path in UI.rglob('*.kt'):
            for icon in re.findall(r'(?:PhoneIcon|DIcon|Glyph)\("([^"]+)"', path.read_text(encoding='utf-8')):
                self.assertIn(icon, known, f'{path}: {icon}')

    def test_compose_resources_setup(self):
        build = (ROOT/'app/build.gradle.kts').read_text(encoding='utf-8')
        self.assertIn('implementation(compose.components.resources)', build)
        self.assertIn('androidResources.enable = true', build)
        self.assertIn('packageOfResClass = "io.github.chenming0v0.oreach.resources"', build)
        self.assertIn('miuix = "0.9.4"', (ROOT/'gradle/libs.versions.toml').read_text(encoding='utf-8'))
        images = (UI/'theme/PrototypeImages.kt').read_text(encoding='utf-8')
        for name in ['prototype_avatar', 'prototype_portrait', 'prototype_landscape']:
            self.assertIn('Res.drawable.' + name, images)

    def test_motion_samples_match_css_exactly(self):
        css = (g.SOURCE.parent/'motion.css').read_text(encoding='utf-8')
        kotlin = (UI/'theme/OreachMotion.kt').read_text(encoding='utf-8')
        for name in ['spring', 'bounce']:
            expected = re.search('--ease-'+name+r': linear\((.*?)\);', css).group(1)
            actual = re.search('val '+name+r': Easing = sampled\(floatArrayOf\((.*?)\)\)', kotlin).group(1)
            self.assertEqual([float(v.strip()) for v in expected.split(',')], [float(v.strip().removesuffix('f')) for v in actual.split(',')])
        for token, value in [('pageMs',620), ('pageStaggerMs',36), ('pressMs',120), ('releaseMs',550), ('exitMs',240)]:
            self.assertIn(f'const val {token} = {value}', kotlin)

    def test_modal_available_height_and_single_popup_owner(self):
        modal = (UI/'theme/PrototypeModal.kt').read_text(encoding='utf-8')
        self.assertIn('bottom = if (desktop) 24.dp else 18.dp', modal)
        self.assertIn('.heightIn(max = maxHeight)', modal)
        self.assertNotIn('660.dp', modal)
        host = (UI/'theme/OreachMiuix.kt').read_text(encoding='utf-8')
        self.assertEqual(1, host.count('            Scaffold('))
        self.assertNotIn('MiuixPopupHost()', host)
        self.assertIn('if (LocalOreachPopupHost.current)', host)

    def test_no_blur_on_text_or_content_layers(self):
        for path in [UI/'phone/PhoneComponents.kt', UI/'desktop/DesktopComponents.kt', *sorted((UI/'theme').glob('*.kt'))]:
            content = path.read_text(encoding='utf-8')
            if '.blur(' in content:
                if path.name == 'PrototypeRouteBackground.kt':
                    self.assertIn('val radius = 26.dp', content)
                    self.assertIn('if (glass) Modifier.blur(radius', content)
                else:
                    self.assertEqual('PrototypeEmptyGlassBackground.kt', path.name)
                    self.assertEqual({'prototypeEmptyGlassMatrix', 'PrototypeEmptyGlassBackground'},
                                     set(re.findall(r'\bfun (\w+)\(', content)))
                    self.assertIn('modifier = Modifier.fillMaxSize().blur(22.dp)', content)
                    self.assertIn('Image(painterResource(Res.drawable.prototype_landscape)', content)
                    self.assertNotIn('content:', content)
                    self.assertNotRegex(content, r'\b(?:BasicText|Text|Column|Button|PhoneButton|DPrimaryButton)\s*\(')

    def test_owned_kotlin_and_generated_files_keep_lf(self):
        files = [UI/'phone/PhoneComponents.kt',UI/'desktop/DesktopComponents.kt',UI/'desktop/DesktopIcons.kt',UI/'session/Glyphs.kt', *sorted((UI/'theme').glob('*.kt'))]
        for p in files:
            self.assertNotIn(b'\r', p.read_bytes(), str(p))
            self.assertTrue(p.read_bytes().endswith(b'\n'))


if __name__ == '__main__':
    unittest.main(verbosity=2)
