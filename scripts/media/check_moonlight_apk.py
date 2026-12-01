# SPDX-License-Identifier: AGPL-3.0-only
"""核对最终 APK 清单及 release R8 映射中的月光初始化和反射入口。"""
import argparse
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

REPO = Path(__file__).resolve().parents[2]
ANDROID = '{http://schemas.android.com/apk/res/android}'
PROVIDER = 'io.github.chenming0v0.oreach.media.client.DecoderInitializationProvider'
ACTIVITIES = {
    'io.github.chenming0v0.oreach.android.media.CloudMediaRouteActivity',
    'io.github.chenming0v0.oreach.android.media.CloudMediaFixtureActivity',
}


def check(manifest, mapping=None, debug=False):
    document = ET.parse(manifest).getroot()
    providers = [p for p in document.findall('./application/provider')
                 if p.get(ANDROID + 'name') == PROVIDER]
    if len(providers) != 1:
        raise ValueError('最终 APK 缺少唯一的月光初始化 Provider')
    provider = providers[0]
    if provider.get(ANDROID + 'exported') != 'false':
        raise ValueError('月光初始化 Provider 必须为非导出组件')
    if provider.get(ANDROID + 'authorities') != document.get('package', '') + '.moonlight-decoder-init':
        raise ValueError('最终 APK 的月光 Provider authority 与 applicationId 不符')
    if debug:
        activities = {p.get(ANDROID + 'name') for p in document.findall('./application/activity')}
        if not ACTIVITIES <= activities:
            raise ValueError('最终 debug APK 缺少云端媒体 Activity')
    fields = []
    if mapping is not None:
        source = REPO / 'engine/client/android/java/io/github/chenming0v0/oreach/media/client/MoonlightAccess.java'
        fields = re.findall(r'field\((MediaCodecDecoderRenderer|MediaCodecHelper)\.class, "(\w+)"\)', source.read_text(encoding='utf-8'))
        if not fields:
            raise ValueError('没有读取到实际月光反射入口')
        classes = {}
        current = None
        for line in Path(mapping).read_text(encoding='utf-8').splitlines():
            match = re.fullmatch(r'(\S+) -> (\S+):', line)
            if match:
                current = match.group(1)
                classes[current] = (match.group(2), [])
            elif current and line.startswith('    ') and not line.lstrip().startswith('#'):
                classes[current][1].append(line.strip())
        for short, field in fields:
            name = 'com.limelight.binding.video.' + short
            renamed, members = classes.get(name, ('', []))
            if renamed != name:
                raise ValueError('R8 未保留月光反射类：' + name)
            if not any(re.fullmatch(r'\S+\s+' + re.escape(field) + r' -> ' + re.escape(field), member) for member in members):
                raise ValueError('R8 未保留月光反射字段：' + name + '.' + field)
    return {'provider': PROVIDER, 'package': document.get('package'), 'debug_activities_checked': debug,
            'r8_fields_checked': len(fields), 'status': 'passed'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--manifest', type=Path, required=True)
    parser.add_argument('--mapping', type=Path)
    parser.add_argument('--debug', action='store_true')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if not args.debug and args.mapping is None:
        parser.error('release 校验必须提供实际 R8 mapping')
    result = check(args.manifest, args.mapping, args.debug)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')
    print(json.dumps(result, ensure_ascii=False))


if __name__ == '__main__':
    main()
