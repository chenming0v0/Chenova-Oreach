# SPDX-License-Identifier: AGPL-3.0-only
"""解析实际 instrumentation 输出并生成扫码测试报告。"""
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[3]
PACKAGE = 'io.github.chenming0v0.oreach.android.scan'
APK_PATHS = {'app': 'androidApp/build/outputs/apk/debug/androidApp-debug.apk',
             'tests': 'androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk'}


def dump(path, data):
    Path(path).write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


def parse_instrumentation(text, stderr, exit_code, contract=None):
    expected = ({(name, method) for name, methods in contract['classes'].items() for method in methods}
                if contract is not None else None)
    starts, finishes, problems = {}, {}, []
    reported_counts = set()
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
        reported_counts.add(fields.get('numtests'))
        if not all(key):
            problems.append('test_status_missing_name')
        elif expected is not None:
            if key not in expected:
                problems.append('unexpected_test_status:' + '#'.join(key))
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
    cases = expected if expected is not None else starts.keys() | finishes.keys()
    if not cases or set(starts) != cases or set(finishes) != cases:
        problems.append('missing_or_extra_tests')
    if re.findall(r'^INSTRUMENTATION_CODE: (-?\d+)\s*$', text, re.M) != ['-1']:
        problems.append('runner_did_not_complete')
    count = contract['count'] if contract is not None else len(cases)
    if reported_counts != {str(count)}:
        problems.append('reported_test_count_mismatch')
    if re.findall(r'^OK \((\d+) tests?\)\s*$', text, re.M) != [str(count)]:
        problems.append('summary_count_mismatch')
    if re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed|shortMsg=', text + '\n' + stderr):
        problems.append('runner_failure')
    if exit_code != 0:
        problems.append('instrumentation_exit_nonzero')
    return {'expected_count': count, 'started_count': len(starts), 'finished_count': len(finishes),
            'passed_count': sum(key in cases and code == 0 for key, code in finishes.items()),
            'problems': sorted(set(problems)),
            'cases': [{'class': name, 'method': method, 'code': finishes.get((name, method)),
                       'started': (name, method) in starts} for name, method in sorted(cases)]}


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
        gate = ET.SubElement(suites, 'testsuite', name='ScanRun', tests='1', failures='1', skipped='0')
        case = ET.SubElement(gate, 'testcase', classname='ScanRun', name='scan_execution')
        ET.SubElement(case, 'failure', message='扫码测试未通过').text = '\n'.join(problems)
    ET.indent(suites)
    ET.ElementTree(suites).write(path, encoding='utf-8', xml_declaration=True)
