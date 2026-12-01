# SPDX-License-Identifier: AGPL-3.0-only
"""在真实云端对固定旧 BMP 各执行一次默认 PSM 3 与稀疏文本 PSM 11。"""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[3]
HOSTED = ROOT / 'scripts/media/hosted_desktop'
sys.path.insert(0, str(HOSTED))
from desktop import hosted_windows
from ocr import extract_ocr, probe_ocr
from prepare import digest, extract_pinned_license, fetch
import ocr_fixture_source as source

TOOL_LOGS = (
    'tesseract-extraction.stdout.log', 'tesseract-extraction.stderr.log',
    'tesseract-extraction.json', 'tesseract-version.stdout.log', 'tesseract-version.stderr.log',
    'tesseract-languages.stdout.log', 'tesseract-languages.stderr.log', 'tesseract-probes.json',
)


def redact(value, paths, token=''):
    for path, marker in paths:
        if path:
            for variant in {str(path), str(path).replace('\\', '/'), str(path).replace('/', '\\')}:
                value = re.sub(re.escape(variant), lambda match: marker, value, flags=re.IGNORECASE)
    return value.replace(token, '<token>') if token else value


def publish_tool_logs(diagnostics, output, paths, token):
    def safe(value):
        if isinstance(value, str):
            return redact(value, paths, token)
        if isinstance(value, list):
            return [safe(item) for item in value]
        if isinstance(value, dict):
            return {key: safe(item) for key, item in value.items()}
        return value

    for name in TOOL_LOGS:
        path = diagnostics / name
        if path.is_file():
            text = path.read_text(encoding='utf-8')
            if path.suffix == '.json':
                source.write_json(output / name, safe(json.loads(text)))
            else:
                (output / name).write_text(safe(text), encoding='utf-8', newline='\n')


def prepare_tools(tools, output, result):
    lock_path = HOSTED / 'ocr-sources.json'
    source.require(digest(lock_path) == source.LOCK_SHA256, '固定 OCR 来源锁摘要不符')
    lock = json.loads(lock_path.read_text(encoding='utf-8'))
    (output / 'ocr-sources.json').write_bytes(lock_path.read_bytes())
    installer, model = tools / 'tesseract-ocr-setup.exe', tools / 'eng.traineddata'
    tess_source, lept_source = tools / 'tesseract-source.tar.gz', tools / 'leptonica-source.tar.gz'
    model_license = tools / 'tessdata-fast-LICENSE'
    downloads = result['downloads'] = {}
    for name, target, record, prefix in (
            ('installer', installer, lock['installer'], ''),
            ('tesseract_source', tess_source, lock['installer'], 'source_'),
            ('leptonica_source', lept_source, lock['leptonica'], 'source_'),
            ('english_model', model, lock['english_model'], ''),
            ('english_model_license', model_license, lock['english_model'], 'license_')):
        downloads[name] = fetch(record[prefix + 'url'], target,
                                record[prefix + 'size'], record[prefix + 'sha256'])
    licenses = result['licenses'] = {}
    for name, archive, record in (('tesseract', tess_source, lock['installer']),
                                   ('leptonica', lept_source, lock['leptonica'])):
        licenses[name] = extract_pinned_license(
            archive, record['license_member'], output / 'licenses' / (name + '-LICENSE'),
            record['license_sha256'])
    shutil.copyfile(model_license, output / 'licenses/tessdata-fast-LICENSE')
    licenses['english_model'] = {'sha256': digest(model_license),
                                'source_url': lock['english_model']['license_url']}
    diagnostics = tools / 'diagnostics'
    diagnostics.mkdir()
    executable = extract_ocr(installer, tools / 'tesseract-5.5.0', diagnostics)
    tessdata = executable.parent / 'tessdata'
    tessdata.mkdir(exist_ok=True)
    shutil.copyfile(model, tessdata / 'eng.traineddata')
    version, languages = probe_ocr(executable, tessdata, diagnostics)
    result['tooling'] = {'version': version, 'languages': languages,
                         'executable_sha256': digest(executable), 'model': 'eng',
                         'english_model_sha256': digest(tessdata / 'eng.traineddata'),
                         'source_lock_sha256': source.LOCK_SHA256}
    source.require(result['tooling']['executable_sha256'] == source.TOOL_SHA256
                   and result['tooling']['english_model_sha256'] == source.MODEL_SHA256,
                   '实际 OCR 工具或模型与旧产物不一致')
    return executable, tessdata


def exact_matches(stdout):
    # 沿用旧 runner 的规则：只忽略大小写和空白，必须包含两个完整固定字符串。
    normalized = ''.join(stdout.split()).lower()
    return {key: value.lower() in normalized for key, value in source.EXPECTED.items()}


def as_text(value):
    return value.decode('utf-8', errors='replace') if isinstance(value, bytes) else (value or '')


def compare(executable, tessdata, picture, output, paths, records):
    for psm, arguments in ((3, []), (11, ['--psm', '11'])):
        source.require(digest(picture) == source.FIXTURE['image_sha256'], '执行前原始 BMP 摘要不符')
        command = [str(executable), str(picture), 'stdout', '--tessdata-dir', str(tessdata),
                   '-l', 'eng', *arguments]
        record = {'psm': psm, 'mode': 'original-default' if psm == 3 else 'sparse-text',
                  'command': ['tesseract.exe', 'fixture/live-1.bmp', 'stdout', '--tessdata-dir',
                              '<tessdata>', '-l', 'eng', *arguments],
                  'input_image_sha256': source.FIXTURE['image_sha256'],
                  'returncode': None, 'stdout': '', 'stderr': '', 'status': 'failed'}
        try:
            completed = subprocess.run(command, check=False, capture_output=True, text=True,
                                       encoding='utf-8', errors='replace', timeout=60)
            record.update(returncode=completed.returncode, stdout=as_text(completed.stdout),
                          stderr=as_text(completed.stderr))
        except subprocess.TimeoutExpired as error:
            record.update(error='timeout-60s', stdout=as_text(error.stdout), stderr=as_text(error.stderr))
        except OSError as error:
            record.update(error=type(error).__name__, stderr=str(error))
        record['matches'] = exact_matches(record['stdout'])
        for key in ('stdout', 'stderr'):
            record[key] = redact(record[key], paths)
        record['input_image_sha256_after'] = digest(picture)
        record['image_unchanged'] = record['input_image_sha256_after'] == source.FIXTURE['image_sha256']
        if (record['returncode'] == 0 and all(record['matches'].values())
                and record['image_unchanged']):
            record['status'] = 'passed'
        records.append(record)
        source.write_json(output / f'psm-{psm}.json', record)
        source.require(record['image_unchanged'], '执行后原始 BMP 摘要改变')
    return records[1]['status'] == 'passed'


def run(args):
    if not hosted_windows():
        raise RuntimeError('固定 OCR 对照仅允许真正 GitHub-hosted Windows x64，同仓运行且禁止 hei1491')
    candidate = {'repository': os.environ['GITHUB_REPOSITORY'],
                 'source_sha': os.environ.get('GITHUB_SHA', ''),
                 'run_id': os.environ.get('GITHUB_RUN_ID', ''),
                 'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT', ''),
                 'runner_environment': os.environ['RUNNER_ENVIRONMENT']}
    source.require(re.fullmatch('[0-9a-f]{40}', candidate['source_sha'])
                   and re.fullmatch('[1-9][0-9]*', candidate['run_id'])
                   and re.fullmatch('[1-9][0-9]*', candidate['run_attempt']), '缺少本次云端 source/run/attempt')
    output, tools = args.output.resolve(), args.tools_root.resolve()
    source.require(output != tools and output not in tools.parents and tools not in output.parents,
                   '工具目录与公开产物目录必须分离')
    source.require(not output.exists() and not tools.exists(), '拒绝复用已有工具或证据目录')
    output.mkdir(parents=True)
    result = {'schema_version': 1, 'kind': 'fixed_artifact_ocr_diagnostic',
              'scope': 'fixed-original-bmp-only', 'status': 'failed', 'stage': 'source',
              'candidate': candidate, 'fixture': dict(source.FIXTURE),
              'expected': dict(source.EXPECTED), 'comparisons': [],
              'created_utc': datetime.now(timezone.utc).isoformat()}
    # 工具子进程不继承 Actions token，原始工具日志也只留在私有工具目录。
    token = os.environ.pop('GH_TOKEN', '')
    paths = [(tools, '<tools>'), (output, '<evidence>'), (ROOT, '<checkout>'),
             (os.environ.get('RUNNER_TEMP', ''), '<runner-temp>')]
    try:
        tools.mkdir(parents=True)
        source.require(bool(token), '缺少 actions:read token')
        archive = tools / 'fixture.zip'
        source.download_archive(token, archive, output)
        picture = source.read_fixture(archive, output)
        result['stage'] = 'tooling'
        executable, tessdata = prepare_tools(tools, output, result)
        result['stage'] = 'comparison'
        passed = compare(executable, tessdata, picture, output, paths, result['comparisons'])
        result.update(stage='complete', status='passed' if passed else 'failed',
                      interpretation='PSM 11 只判定这张旧原图的识别；媒体闭环需单独验收')
        if not passed:
            result['error'] = 'PSM 11 未同时识别固定 nonce 与完整输入文本，或执行失败'
    except Exception as error:
        result['error'] = redact(f'{type(error).__name__}: {error}', paths, token)
        raise
    finally:
        try:
            publish_tool_logs(tools / 'diagnostics', output, paths, token)
        except Exception as error:
            result.update(status='failed', diagnostic_error=type(error).__name__)
        result['finished_utc'] = datetime.now(timezone.utc).isoformat()
        source.write_json(output / 'result.json', result)
        files = [{'path': path.relative_to(output).as_posix(), 'size': path.stat().st_size,
                  'sha256': digest(path)} for path in sorted(output.rglob('*')) if path.is_file()]
        source.write_json(output / 'manifest.json', {'candidate': candidate, 'files': files})
    return result['status'] == 'passed'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--tools-root', type=Path, required=True)
    args = parser.parse_args()
    try:
        return 0 if run(args) else 1
    except Exception:
        print('固定 OCR 对照失败；云端已创建产物目录时请查看 result.json。', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
