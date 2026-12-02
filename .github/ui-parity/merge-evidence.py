"""汇总独立分片，核对用例完整性和同版来源；本机可静态验证归档逻辑。"""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET


def read_json(path):
    return json.loads(path.read_text(encoding='utf-8'))


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def test_keys(report):
    keys = []

    def visit(suite):
        for spec in suite.get('specs', []):
            filename = spec['file'].replace('\\', '/').rsplit('/', 1)[-1]
            for test in spec['tests']:
                keys.append((filename, spec['line'], spec['column'], spec['title'], test['projectName']))
        for child in suite.get('suites', []):
            visit(child)

    visit(report)
    return Counter(keys)


def collect(source, output):
    shards = sorted(path for path in source.iterdir() if path.is_dir())
    copied = {}
    for shard in shards:
        for kind in ('test-results', 'blob-report'):
            for original in sorted((shard / kind).rglob('*')):
                if not original.is_file():
                    continue
                relative = Path('qa') / kind / original.relative_to(shard / kind)
                if relative in copied:
                    raise ValueError(f'分片证据重名：{relative} ({copied[relative]} / {shard.name})')
                target = output / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(original, target)
                copied[relative] = shard.name
    write_json(output / 'build/diagnostics/shards.json', {
        'shards': [path.name for path in shards], 'files': len(copied),
    })
    print(f'已汇总 {len(shards)} 个独立分片、{len(copied)} 个证据文件')


def verify(source, output):
    errors = []

    def check(condition, message):
        if not condition:
            errors.append(message)

    sha = os.environ['GITHUB_SHA']
    run_id = os.environ['GITHUB_RUN_ID']
    attempt = int(os.environ['GITHUB_RUN_ATTEMPT'])
    count = int(os.environ['SHARD_TOTAL'])
    expected_shards = {f'ui-parity-shard-{i}-{sha}-attempt-{attempt}' for i in range(1, count + 1)}
    actual_shards = {path.name for path in source.iterdir() if path.is_dir()}
    check(actual_shards == expected_shards, f'分片集合不完整：{sorted(actual_shards ^ expected_shards)}')
    build = read_json(output / 'build/dist/wasmJs/productionExecutable/BUILD-INFO.json')
    check(build['oreach_commit'] == build['oreach_gitlink'] == sha, '构建提交不匹配')
    check(str(build['run_id']) == run_id and int(build['run_attempt']) == attempt, '构建运行来源不匹配')
    shared = read_json(output / 'build/diagnostics/shared-tests-source.json')
    check(shared == build['shared_source_snapshot'], '共享测试与截图的源码快照不同')
    expected = test_keys(read_json(output / 'build/diagnostics/expected-tests.json'))
    report = read_json(output / 'qa/test-results/results.json')
    actual = test_keys(report)
    check(actual == expected, f'用例覆盖不一致：缺少 {sum((expected - actual).values())}，多出 {sum((actual - expected).values())}')
    check(all(value == 1 for value in actual.values()), '同一用例被多个分片重复执行')
    stats = report['stats']
    check(stats['expected'] == sum(expected.values()), '存在未成功的浏览器用例')
    check(not any(stats[key] for key in ('unexpected', 'skipped', 'flaky')), '存在失败、跳过或不稳定用例')
    check(not report['errors'], '浏览器报告含运行错误')
    comparisons = list((output / 'qa/test-results').rglob('*-comparison.json'))
    matrix = [path for path in comparisons if path.parent.name.startswith('parity-matrix-')]
    check(len(matrix) == 64, f'主页矩阵不完整：{len(matrix)}/64')
    for path in comparisons:
        meta = read_json(path)
        check(meta['oreach_commit'] == sha and str(meta['run_id']) == run_id
              and int(meta['run_attempt']) == attempt, f'截图版本不匹配：{path.name}')
        check(meta['shared_sources_sha256'] == shared['sha256'], f'截图源码摘要不匹配：{path.name}')
        for field in ('app_image', 'reference_image', 'difference_image', 'pair_image'):
            check((path.parent / meta[field]).is_file(), f'缺图：{path.name}/{field}')
    xml_files = list((output / 'build/test-results').rglob('TEST-*.xml'))
    shared_count = 0
    for path in xml_files:
        suite = ET.parse(path).getroot()
        shared_count += int(suite.attrib.get('tests', 0))
        check(not any(int(suite.attrib.get(key, 0)) for key in ('failures', 'errors', 'skipped')),
              f'共享测试未通过：{path.name}')
    check(shared_count > 0, '缺少共享测试结果')
    check(os.environ['SCREENSHOTS_RESULT'] == 'success', '截图分片 job 未全部成功')
    check(os.environ['SHARED_TESTS_RESULT'] == 'success', '共享测试 job 未成功')
    summary = {
        'commit': sha, 'run_id': run_id, 'attempt': attempt, 'shards': len(actual_shards),
        'scheduled_tests': sum(expected.values()), 'browser_stats': stats, 'shared_tests': shared_count,
        'matrix_pairs': len(matrix), 'comparison_pairs': len(comparisons), 'errors': errors,
    }
    write_json(output / 'build/diagnostics/parallel-summary.json', summary)
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf-8') as stream:
            stream.write(f"## 并行界面验收\n\n- 截图分片：{len(actual_shards)}/{count}\n"
                         f"- 浏览器用例：{stats['expected']}/{sum(expected.values())}\n"
                         f"- 共享测试：{shared_count}\n- 主页对照：{len(matrix)}/64\n"
                         f"- 全部对照：{len(comparisons)}\n")
            for error in errors:
                stream.write(f'- 错误：{error}\n')
    if errors:
        raise SystemExit('；'.join(errors))


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('action', choices=['collect', 'verify'])
    parser.add_argument('source', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    (collect if args.action == 'collect' else verify)(args.source, args.output)
