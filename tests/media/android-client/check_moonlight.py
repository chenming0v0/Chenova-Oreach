#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""只用 Python 读取源码、文件夹具和归档；无编译、JVM、Android或媒体进程。"""
import argparse
import json
import re
import sys
import tarfile
import xml.etree.ElementTree as ET
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
BASE = REPO / 'engine/client/android'
JAVA = BASE / 'java/io/github/chenming0v0/oreach/media/client'
VENDOR = BASE / 'vendor/moonlight-android'


def text(path):
    return path.read_text(encoding='utf-8')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dependency-path', type=Path)
    parser.add_argument('--archive', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    if args.dependency_path:
        sys.path.insert(0, str(args.dependency_path))
    from tree_sitter import Language, Parser
    import tree_sitter_java
    from annexb_source_fixture import check_fixtures
    java_parser = Parser(Language(tree_sitter_java.language()))
    manifest = json.loads(text(VENDOR / 'manifest.json'))
    assert manifest['revision'] == 'b48494cb96bff23d8886c4775cc4f39a1075495d'
    archive = None
    if args.archive:
        assert args.archive.stat().st_size > 0
        archive = tarfile.open(args.archive)
    for file in manifest['files']:
        data = (VENDOR / file['path']).read_bytes()
        assert len(data) == file['bytes'], file['path']
        if archive and not file.get('local_changes'):
            member = 'moonlight-android-' + manifest['revision'] + '/' + file['path']
            assert data == archive.extractfile(member).read(), file['path']
    if archive:
        archive.close()
    assert (BASE / 'LICENSE.GPL-3.0').read_bytes() == (VENDOR / 'LICENSE.txt').read_bytes()
    upstream_java = VENDOR / 'app/src/main/java'
    renderer = text(upstream_java / 'com/limelight/binding/video/MediaCodecDecoderRenderer.java')
    helper = text(upstream_java / 'com/limelight/binding/video/MediaCodecHelper.java')
    bridge = text(JAVA / 'NativeBridge.java')
    decoder = text(JAVA / 'MoonlightDecoder.java')
    adapter = text(JAVA / 'MoonlightRenderer.java')
    annex = text(JAVA / 'AnnexBUnits.java')
    gradle = text(REPO / 'androidApp/build.gradle.kts')
    keep = text(BASE / 'moonlight-rules.pro')
    for name in ['CodecDecoder', 'CodecSelector', 'AvcAccessUnit']:
        assert not (JAVA / (name + '.java')).exists()
        assert not re.search(r'\b' + name + r'\b', bridge + decoder + gradle)
    for src in ['java', 'compat', 'vendor/moonlight-android/app/src/main/java']:
        assert f'java.srcDir("../engine/client/android/{src}")' in gradle
    assert 'implementation("org.jcodec:jcodec:0.2.5")' in gradle
    assert 'proguardFile("../engine/client/android/moonlight-rules.pro")' in gradle
    android_name = '{http://schemas.android.com/apk/res/android}name'
    for variant in ['debug', 'release']:
        relative = f'manifests/{variant}/AndroidManifest.xml'
        assert f'sourceSets.getByName("{variant}").manifest.srcFile("../engine/client/android/{relative}")' in gradle
        parsed = ET.parse(BASE / relative)
        providers = parsed.findall('./application/provider')
        assert any(p.attrib[android_name].endswith('.DecoderInitializationProvider') for p in providers)
        original = REPO / f'androidApp/src/{variant}/AndroidManifest.xml'
        if original.exists():
            actual_activities = {p.attrib[android_name] for p in parsed.findall('./application/activity')}
            for activity in ET.parse(original).findall('./application/activity'):
                assert activity.attrib[android_name] in actual_activities
    fields = re.findall(r'field\((MediaCodecDecoderRenderer|MediaCodecHelper)\.class, "(\w+)"\)', text(JAVA / 'MoonlightAccess.java'))
    expected_fields = {
        ('MediaCodecDecoderRenderer', name) for name in [
            'videoDecoder', 'lastTimestampUs', 'numFramesOut', 'codecRecoveryAttempts', 'rendererThread',
            'codecRecoveryMonitor', 'avcDecoder', 'hevcDecoder', 'av1Decoder',
        ]
    } | {('MediaCodecHelper', 'preferredDecoders')}
    assert len(fields) == len(expected_fields) and set(fields) == expected_fields
    for cls, field in fields:
        upstream = renderer if cls == 'MediaCodecDecoderRenderer' else helper
        assert re.search(r'private [^;\n]*\b' + field + r'\b', upstream), field
        assert f'-keep class com.limelight.binding.video.{cls} {{ *; }}' in keep
    # 所有上游 com.limelight import 必须连接真实 vendor 或独立 compat 文件。
    for path in upstream_java.rglob('*.java'):
        for symbol in re.findall(r'^import (com\.limelight\.[\w.]+);', text(path), re.M):
            relative = Path(symbol.replace('.', '/') + '.java')
            assert (upstream_java / relative).exists() or (BASE / 'compat' / relative).exists(), symbol
    resources = {s.attrib['name'] for s in ET.parse(REPO / 'androidApp/src/main/res/values/moonlight_decoder.xml').getroot()}
    assert set(re.findall(r'R.string.(perf_overlay_\w+)', renderer)) == resources
    compat = text(BASE / 'compat/com/limelight/nvstream/jni/MoonBridge.java')
    for constant in set(re.findall(r'MoonBridge\.([A-Z_0-9]+)', renderer)):
        assert re.search(r'\b' + constant + r'\b', compat), constant
    # 真实工厂→上游输入/输出、错误及销毁接线；codec token 与实现覆盖分开传递。
    for token in ['new MoonlightDecoder(surface, this)', 'video.submit(data, frame, pts, keyFrame)',
                  'video.capabilities(w, h, fps, codec, forcedImplementation)',
                  'video.setup(w, h, fps, color, codec, forcedImplementation)', 'MoonlightCapabilities.capabilities()',
                  'video.decodedCount()', 'emit(5,', 'emit(6,', 'emit(8,', 'emit(9,', 'emit(10,', 'emit(11,']:
        assert token in bridge, token
    capabilities = text(JAVA / 'MoonlightCapabilities.java')
    for token in ['select(String codec, int width, int height, int fps, String forcedImplementation)',
                  'candidate.getName().equals(forcedImplementation)', 'eligible(candidate, codec, width, height, fps)']:
        assert token in capabilities, token
    for token in ['new MoonlightRenderer(', 'MoonBridge.VIDEO_FORMAT_AV1_MAIN8', 'MoonBridge.VIDEO_FORMAT_H265',
                  'MoonBridge.VIDEO_FORMAT_H264', 'renderer.setup(format, width, height, fps)', 'renderer.start()',
                  'AnnexBUnits.copy(borrowed, selection.codec, keyFrame)', 'renderer.submitDecodeUnit(parameter.bytes',
                  'renderer.submitPicture(units.picture, frame, pts', 'MoonBridge.DR_NEED_IDR', 'events.needIdr(); return 1;',
                  'current.prepareForStop()', 'renderer.stop()', 'renderer.cleanup()', 'callbacks.quitSafely(); callbacks.join()',
                  'setUncaughtExceptionHandler']:
        assert token in decoder, token
    for token in ['extends MediaCodecDecoderRenderer', 'super.initializeDecoder(throwOnCodecError)',
                  'super.submitDecodeUnit(bytes, bytes.length, MoonBridge.BUFFER_TYPE_PICDATA',
                  'codec.setOnFrameRenderedListener(this::onRendered, callbacks)',
                  'new Stamp(frame, pts)', 'stamps.remove(timestamp)', 'events.decoded(stamp.frame, stamp.pts)',
                  'events.presented(stamp.frame, stamp.pts, ns)', '!accepting || source != observedCodec']:
        assert token in adapter, token
    for path in JAVA.glob('*.java'):
        source = text(path)
        assert not re.search(r'\.(?:dequeueInputBuffer|queueInputBuffer|dequeueOutputBuffer|releaseOutputBuffer|createByCodecName)\(', source), path
        assert not re.search(r'\b(?:H264Utils|SeqParameterSet|VUIParameters|patchSps)\b', source), path
    assert 'numFramesOut++;' in renderer and 'videoDecoder.dequeueOutputBuffer(info,' in renderer
    assert 'return MoonBridge.DR_NEED_IDR;' in renderer
    assert 'jclass selector = bridge;' in text(BASE / 'native/decoder_jni.cpp')
    # stop 必须先绕开提交锁取消，避免 fetchNextInputBuffer 卡住 destroy/detach。
    stop = decoder[decoder.index('    void stop()'):decoder.index('    private void joinRenderer()')]
    assert 'synchronized' not in stop and 'stopping = true;' in stop
    # 解释生产分包源码的语法树，而非另写一套分包算法。
    fixtures = json.loads(text(Path(__file__).with_name('annexb-fixtures.json')))
    count = check_fixtures(annex.encode(), java_parser, fixtures)
    result = {'vendored_file_sizes_checked': len(manifest['files']), 'archive_verified': bool(args.archive),
              'jni_descriptors_checked_by': 'check_sources.py', 'private_upstream_fields_checked': len(fields),
              'annexb_production_source_fixtures': count, 'wiring': 'passed',
              'compiled': False, 'media_runtime_executed': False}
    if args.output:
        args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
