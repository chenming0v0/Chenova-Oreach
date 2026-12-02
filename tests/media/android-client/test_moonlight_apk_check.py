# SPDX-License-Identifier: AGPL-3.0-only
"""check_moonlight_apk 的 dex 字符串池校验；构造最小 dex，不依赖 Android 工具链。"""
import struct
import sys
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'scripts/media'))
import check_moonlight_apk as checker

CLASSES = ('MediaCodecDecoderRenderer', 'MediaCodecHelper')
FIELDS = {
    'MediaCodecDecoderRenderer': ('videoDecoder', 'lastTimestampUs', 'numFramesOut', 'codecRecoveryAttempts',
                                  'rendererThread', 'codecRecoveryMonitor', 'avcDecoder'),
    'MediaCodecHelper': ('preferredDecoders',),
}
MANIFEST = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="io.github.chenming0v0.oreach.control2">
  <application>
    <provider android:name="io.github.chenming0v0.oreach.media.client.DecoderInitializationProvider"
        android:exported="false"
        android:authorities="io.github.chenming0v0.oreach.control2.moonlight-decoder-init"/>
  </application>
</manifest>
'''
MAPPING = ''.join(f'com.limelight.binding.video.{name} -> com.limelight.binding.video.{name}:\n' for name in CLASSES)


def dex(strings):
    data = bytearray()
    offsets = []
    for text in strings:
        offsets.append(len(data))
        encoded = text.encode()
        assert len(encoded) < 0x80
        data += bytes([len(encoded)]) + encoded + b'\x00'
    table = b''.join(struct.pack('<I', 0x70 + len(offsets) * 4 + offset) for offset in offsets)
    header = bytearray(0x70)
    header[0:8] = b'dex\n035\x00'
    struct.pack_into('<I', header, 32, 0x70 + len(table) + len(data))
    struct.pack_into('<I', header, 56, len(offsets))
    struct.pack_into('<I', header, 60, 0x70)
    return bytes(header) + table + bytes(data)


class MoonlightApkCheckTests(unittest.TestCase):
    def setUp(self):
        self.work = Path(self.id().replace('.', '-'))
        self.work.mkdir(exist_ok=True)
        self.manifest = self.work / 'AndroidManifest.xml'
        self.manifest.write_text(MANIFEST, encoding='utf-8')
        self.mapping = self.work / 'mapping.txt'
        self.mapping.write_text(MAPPING, encoding='utf-8')

    def tearDown(self):
        for path in sorted(self.work.rglob('*'), reverse=True):
            path.unlink() if path.is_file() else path.rmdir()
        self.work.rmdir()

    def apk(self, name, strings):
        path = self.work / name
        with zipfile.ZipFile(path, 'x') as archive:
            archive.writestr('classes.dex', dex(strings))
        return path

    def strings(self):
        return ['Lcom/limelight/binding/video/' + name + ';' for name in CLASSES] + \
               [field for fields in FIELDS.values() for field in fields]

    def test_identity_kept_fields_are_proven_by_dex_not_mapping(self):
        # R8 mapping 不输出保持原名的成员行，但最终 dex 必须保留反射入口。
        self.assertNotIn('videoDecoder ->', MAPPING)
        result = checker.check(self.manifest, self.mapping, False, self.apk('ok.apk', self.strings()))
        self.assertEqual((result['r8_fields_checked'], result['status']), (8, 'passed'))

    def test_renamed_or_removed_field_fails(self):
        for missing in ('videoDecoder', 'preferredDecoders'):
            with self.subTest(missing=missing):
                strings = [value for value in self.strings() if value != missing]
                with self.assertRaises(ValueError):
                    checker.check(self.manifest, self.mapping, False, self.apk(missing + '.apk', strings))

    def test_renamed_class_fails(self):
        mapping = self.work / 'renamed.txt'
        mapping.write_text(MAPPING.replace(
            'MediaCodecDecoderRenderer -> com.limelight.binding.video.MediaCodecDecoderRenderer',
            'MediaCodecDecoderRenderer -> a'), encoding='utf-8')
        with self.assertRaises(ValueError):
            checker.check(self.manifest, mapping, False, self.apk('renamed.apk', self.strings()))

    def test_release_requires_apk(self):
        with self.assertRaises(ValueError):
            checker.check(self.manifest, self.mapping, False, None)


if __name__ == '__main__':
    unittest.main(verbosity=2)
