# SPDX-License-Identifier: AGPL-3.0-only
"""媒体 instrumentation 的运行选择器、结果解析与测试报告。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

from scan_contract import parse_instrumentation

ROOT = Path(__file__).resolve().parents[3]
PREFIX = 'io.github.chenming0v0.oreach.android.media.'
CLASSES = tuple(PREFIX + name for name in (
    'client.AndroidMediaSinkTest', 'client.ClientInputMapperTest', 'client.AndroidMediaViewPointerCaptureTest',
    'app.CloudRegistrationDiagnosticsTest', 'host.CloudUiSearchTest',
    'ClientPlaybackVolumeTest', 'client.SessionVolumeNativeSinkTest', 'AndroidPipOwnerTest', 'AndroidPipAvailabilityTest',
    'AndroidStreamConfigurationTest', 'host.StreamConfigurationHostTest', 'host.DisplayInputGeometryTest',
)) + (
    'io.github.chenming0v0.oreach.media.client.AudioOutputVolumeTest',
    'io.github.chenming0v0.oreach.media.client.StreamOutputObservationTest',
    'io.github.chenming0v0.oreach.media.client.StreamOutputObservationDeviceTest',
    PREFIX + 'CurrentStreamConfigurationTest',
    PREFIX + 'host.StreamChangeHostTest',
    PREFIX + 'AndroidProductionInputTest',
)


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def dump(path, value):
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


def masked(text):
    # 屏蔽注释和字符串中的花括号/@Test，按类体取方法，不能把同文件系统测试混入单机名单。
    return re.sub(r'//[^\n]*|/\*.*?\*/|""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'',
                  lambda m: re.sub(r'[^\n]', ' ', m.group()), text, flags=re.S)


def source_contract(root=ROOT, selectors=CLASSES):
    selected = {}
    for selector in selectors:
        name, _, method = selector.partition('#')
        if name in selected:
            raise ValueError('duplicate class selector: ' + name)
        selected[name] = method or None
    found, sources = {}, {}
    for path in sorted((Path(root) / 'androidApp/src/androidTest').rglob('*')):
        if path.suffix not in ('.kt', '.java'):
            continue
        code = masked(path.read_text(encoding='utf-8'))
        package = re.search(r'^package\s+([\w.]+)', code, re.M)
        if not package:
            continue
        for match in re.finditer(r'\bclass\s+(\w+)\b', code):
            name = package[1] + '.' + match[1]
            if name not in selected:
                continue
            if name in found:
                raise ValueError('duplicate test class: ' + name)
            start = code.index('{', match.end())
            end, depth = start + 1, 1
            while depth and end < len(code):
                depth += (code[end] == '{') - (code[end] == '}')
                end += 1
            body = code[start + 1:end - 1]
            methods = re.findall(r'@(?:org\.junit\.)?Test\b(?:\([^)]*\))?\s+(?:fun|public\s+void)\s+(\w+)\s*\(', body)
            if depth or not methods or len(set(methods)) != len(methods) or re.search(r'@(?:org\.junit\.)?Ignore\b', body):
                raise ValueError('invalid required test class: ' + name)
            method = selected[name]
            if method and method not in methods:
                raise ValueError('required method absent: ' + name + '#' + method)
            found[name] = [method] if method else sorted(methods)
            sources[path.relative_to(root).as_posix()] = digest(path)
    if set(found) != set(selected):
        raise ValueError('required classes absent: ' + ','.join(sorted(set(selected) - set(found))))
    return {'classes': dict(sorted(found.items())), 'count': sum(map(len, found.values())),
            'source_hashes': dict(sorted(sources.items()))}


def apk_record(path):
    path = Path(path)
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(set(names)) != len(names) or archive.testzip() is not None:
            raise ValueError('invalid APK ZIP: ' + str(path))
        libraries = {name: hashlib.sha256(archive.read(name)).hexdigest() for name in names
                     if name.startswith('lib/') and name.endswith('.so')}
    if not libraries:
        raise ValueError('APK has no actual JNI libraries: ' + str(path))
    return {'sha256': digest(path), 'bytes': path.stat().st_size, 'jni': libraries}


def write_junit(path, result, problems):
    suites = ET.Element('testsuites')
    cases = result.get('cases', [])
    suite = ET.SubElement(suites, 'testsuite', name='AndroidMedia', tests=str(len(cases)), skipped='0',
                          failures=str(sum(c['code'] != 0 or not c['started'] for c in cases)))
    for case in cases:
        node = ET.SubElement(suite, 'testcase', classname=case['class'], name=case['method'])
        if case['code'] != 0 or not case['started']:
            ET.SubElement(node, 'failure', message='未执行、失败或跳过').text = str(case['code'])
    if problems:
        gate = ET.SubElement(suites, 'testsuite', name='MediaRun', tests='1', failures='1', skipped='0')
        ET.SubElement(ET.SubElement(gate, 'testcase', name='instrumentation'), 'failure').text = '\n'.join(problems)
    ET.indent(suites)
    ET.ElementTree(suites).write(path, encoding='utf-8', xml_declaration=True)


def check_test(path, selector, exit_code=0, root=ROOT):
    contract = source_contract(root, (selector if selector.startswith('io.') else PREFIX + selector,))
    result = parse_instrumentation(Path(path).read_text(encoding='utf-8', errors='replace'), '', exit_code, contract)
    write_junit(Path(path).with_suffix('.xml'), result, result['problems'])
    if result['problems']:
        raise ValueError('instrumentation contract: ' + ', '.join(result['problems']))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    commands.add_parser('classes')
    verify = commands.add_parser('verify')
    verify.add_argument('--output', type=Path, required=True)
    verify.add_argument('--exit-code', type=int, required=True)
    args = parser.parse_args()
    if args.action == 'classes':
        print(','.join(CLASSES))
        return 0
    problems, result = [], {}
    try:
        result = parse_instrumentation((args.output / 'instrumentation.stdout.txt').read_text(encoding='utf-8', errors='replace'),
            (args.output / 'instrumentation.stderr.txt').read_text(encoding='utf-8', errors='replace'), args.exit_code)
        problems.extend(result['problems'])
    except OSError as failure:
        problems.append(str(failure))
    dump(args.output / 'media-test-result.json', dict(status='failed' if problems else 'passed',
        instrumentation=result, problems=problems))
    write_junit(args.output / 'media-junit.xml', result, problems)
    if problems:
        print('Android instrumentation 未通过：' + ', '.join(problems))
    return int(bool(problems))


if __name__ == '__main__':
    raise SystemExit(main())
