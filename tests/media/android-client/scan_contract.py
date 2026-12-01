# SPDX-License-Identifier: AGPL-3.0-only
"""扫码 instrumentation 的源码清单、APK 来源和严格结果验收；本模块只处理文件与文本。"""
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[3]
PACKAGE = 'io.github.chenming0v0.oreach.android.scan'
TEST_ROOT = Path('androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/scan')
COUNTS = {'AndroidScanToolsTest': 10, 'ScanImageDecoderTest': 7, 'AndroidScanCameraTest': 3,
          'ScanToolsUserPathTest': 1, 'AndroidScanCameraEpochTest': 2}
APK_PATHS = {'app': 'androidApp/build/outputs/apk/debug/androidApp-debug.apk',
             'tests': 'androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk'}
IDENTITY_KEYS = ('repository', 'source_sha', 'run_id', 'run_attempt')


def sha256(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as source:
        for block in iter(lambda: source.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def dump(path, data):
    Path(path).write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


def source_contract(root=ROOT):
    classes, sources = {}, {}
    for name, count in COUNTS.items():
        path = root / TEST_ROOT / (name + '.kt')
        text = path.read_text(encoding='utf-8')
        if not re.search(r'^package ' + re.escape(PACKAGE) + r'\s*$', text, re.M) or not re.search(r'\bclass ' + name + r'\b', text):
            raise ValueError('scan_test_class_mismatch:' + name)
        # 必需用例必须有名称；不接受忽略注解或新增未纳入清单的 @Test。
        methods = re.findall(r'@Test\s+fun\s+(\w+)\s*\(', text)
        if len(methods) != count or len(set(methods)) != count or len(re.findall(r'@Test\b', text)) != count or '@Ignore' in text:
            raise ValueError('scan_test_count_mismatch:' + name)
        classes[PACKAGE + '.' + name] = sorted(methods)
        sources[path.relative_to(root).as_posix()] = sha256(path)
    found = {p.stem for p in (root / TEST_ROOT).glob('*Test.kt')}
    if found != set(COUNTS):
        raise ValueError('scan_test_inventory_mismatch')
    return {'classes': classes, 'count': sum(COUNTS.values()), 'source_hashes': sources}


def apk_records(root):
    result = {}
    for role, relative in APK_PATHS.items():
        path = root / relative
        if not path.is_file() or path.stat().st_size == 0:
            raise ValueError('missing_apk:' + role)
        result[role] = {'path': relative, 'bytes': path.stat().st_size, 'sha256': sha256(path)}
    return result


def verify_apks(manifest, identity, incoming, contract):
    if manifest.get('schema_version') != 1 or manifest.get('stage') != 'scan-apks-built':
        raise ValueError('invalid_apk_manifest')
    for key in IDENTITY_KEYS:
        if not identity.get(key) or manifest.get(key) != identity[key]:
            raise ValueError('apk_source_mismatch:' + key)
    if manifest.get('runner_environment') != 'github-hosted' or manifest.get('contract') != contract:
        raise ValueError('apk_contract_mismatch')
    if manifest.get('apks') != apk_records(incoming):
        raise ValueError('apk_hash_mismatch')


def parse_instrumentation(text, stderr, exit_code, contract):
    expected = {(name, method) for name, methods in contract['classes'].items() for method in methods}
    starts, finishes, problems = {}, {}, []
    fields = {}
    for line in text.splitlines():
        match = re.fullmatch(r'INSTRUMENTATION_STATUS: (\w+)=(.*)', line)
        if match:
            fields[match[1]] = match[2]
            continue
        match = re.fullmatch(r'INSTRUMENTATION_STATUS_CODE: (-?\d+)', line)
        if not match:
            continue
        code = int(match[1])
        key = (fields.get('class', ''), fields.get('test', ''))
        if key not in expected:
            problems.append('unexpected_test_status:' + '#'.join(key))
        elif fields.get('numtests') != str(contract['count']):
            problems.append('reported_test_count_mismatch')
        if code == 1:
            if key in starts or key in finishes:
                problems.append('duplicate_start:' + '#'.join(key))
            starts[key] = code
        else:
            if key not in starts or key in finishes:
                problems.append('unmatched_finish:' + '#'.join(key))
            finishes[key] = code
            if code != 0:
                problems.append('test_failed_or_skipped:' + '#'.join(key) + ':' + str(code))
        fields = {}
    if fields:
        problems.append('unfinished_status_bundle')
    if set(starts) != expected or set(finishes) != expected:
        problems.append('missing_or_extra_tests')
    if re.findall(r'^INSTRUMENTATION_CODE: (-?\d+)\s*$', text, re.M) != ['-1']:
        problems.append('runner_did_not_complete')
    if re.findall(r'^OK \((\d+) tests?\)\s*$', text, re.M) != [str(contract['count'])]:
        problems.append('summary_count_mismatch')
    if re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed|shortMsg=', text + '\n' + stderr):
        problems.append('runner_failure')
    if exit_code != 0:
        problems.append('instrumentation_exit_nonzero')
    return {'expected_count': contract['count'], 'started_count': len(starts), 'finished_count': len(finishes),
            'passed_count': sum(key in expected and code == 0 for key, code in finishes.items()),
            'problems': sorted(set(problems)),
            'cases': [{'class': name, 'method': method, 'code': finishes.get((name, method)),
                       'started': (name, method) in starts} for name, method in sorted(expected)]}


def write_junit(path, result, problems):
    suites = ET.Element('testsuites')
    cases = result.get('cases', [])
    failed = sum(case['code'] != 0 or not case['started'] for case in cases)
    suite = ET.SubElement(suites, 'testsuite', name='AndroidScan', tests=str(len(cases)), failures=str(failed), skipped='0')
    for case in cases:
        node = ET.SubElement(suite, 'testcase', classname=case['class'], name=case['method'])
        if case['code'] != 0 or not case['started']:
            ET.SubElement(node, 'failure', message='未完成、失败或跳过均拒绝').text = str(case['code'])
    if problems:
        gate = ET.SubElement(suites, 'testsuite', name='ScanEvidence', tests='1', failures='1', skipped='0')
        case = ET.SubElement(gate, 'testcase', classname='ScanEvidence', name='complete_source_bound_execution')
        ET.SubElement(case, 'failure', message='扫码云端证据不完整').text = '\n'.join(problems)
    ET.indent(suites)
    ET.ElementTree(suites).write(path, encoding='utf-8', xml_declaration=True)
