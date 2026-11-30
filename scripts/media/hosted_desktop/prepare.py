# SPDX-License-Identifier: AGPL-3.0-only
"""在临时 GitHub-hosted Windows VM 准备签名音频端点和固定 OCR。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import urllib.request
from urllib.parse import urlparse
from datetime import datetime, timezone

from desktop import desktop_snapshot, hosted_windows

HERE = Path(__file__).resolve().parent


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def fetch(url, target, expected_size, expected_hash):
    target.parent.mkdir(parents=True, exist_ok=True)
    request = urllib.request.Request(url, headers={'User-Agent': 'Chenova-Oreach-hosted-media'})
    with urllib.request.urlopen(request, timeout=120) as response, target.open('wb') as output:
        final_url = urlparse(response.geturl())._replace(query='', fragment='').geturl()
        if urlparse(final_url).hostname not in {'github.com', 'objects.githubusercontent.com',
                                                'release-assets.githubusercontent.com',
                                                'codeload.github.com', 'raw.githubusercontent.com'}:
            raise ValueError('固定 OCR 来源发生意外跳转')
        shutil.copyfileobj(response, output)
    actual_size = target.stat().st_size
    actual_hash = digest(target)
    record = {'url': url, 'final_url': final_url, 'expected_size': expected_size,
              'actual_size': actual_size, 'expected_sha256': expected_hash,
              'actual_sha256': actual_hash}
    if actual_size != expected_size or actual_hash != expected_hash:
        raise ValueError(f'固定 OCR 下载长度或 SHA-256 不匹配：{url}; expected={expected_size}/{expected_hash}; actual={actual_size}/{actual_hash}')
    return record


def extract_pinned_license(archive_path, member_name, target, expected_hash):
    with tarfile.open(archive_path, 'r:gz') as archive:
        candidates = [member for member in archive.getmembers()
                      if member.isfile() and member.name == member_name]
        if len(candidates) != 1:
            raise ValueError('固定源码归档缺少唯一许可文件：' + member_name)
        stream = archive.extractfile(candidates[0])
        if stream is None:
            raise ValueError('无法读取固定源码许可：' + member_name)
        data = stream.read()
    actual = hashlib.sha256(data).hexdigest()
    if actual != expected_hash:
        raise ValueError('固定源码许可摘要不符：' + member_name)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(data)
    return {'archive_member': member_name, 'sha256': actual, 'size': len(data)}


def run(args):
    if not hosted_windows():
        raise RuntimeError('OCR 与媒体桌面准备仅允许真正 GitHub-hosted Windows x64')
    output = args.output.resolve()
    tools = args.tools_root.resolve()
    output.mkdir(parents=True, exist_ok=True)
    tools.mkdir(parents=True, exist_ok=True)
    result_path = output / 'preparation.json'
    if result_path.exists() and json.loads(result_path.read_text(encoding='utf-8')).get('status') != 'pending':
        raise RuntimeError('拒绝复用非 pending 的交互准备目录')
    result = {'schema_version': 1, 'status': 'failed', 'stage': 'preflight',
              'repository': os.environ.get('GITHUB_REPOSITORY'),
              'source_sha': os.environ.get('GITHUB_SHA'),
              'run_id': os.environ.get('GITHUB_RUN_ID'),
              'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
              'runner_environment': os.environ.get('RUNNER_ENVIRONMENT'),
              'created_utc': datetime.now(timezone.utc).isoformat()}
    result_path.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    try:
        if tools == output or output in tools.parents or tools in output.parents:
            raise ValueError('工具安装目录与公开证据目录必须分离')
        if (not result['source_sha'] or len(result['source_sha']) != 40
                or not result['run_id'] or not result['run_attempt']):
            raise RuntimeError('缺少当前 GitHub run/source 身份')
        result['desktop'] = desktop_snapshot()
        if result['desktop']['session_id'] == 0 or not result['desktop']['user_interactive']:
            raise RuntimeError('GitHub-hosted Windows 交互窗口处于 Session 0 或不可交互会话')
        (output / 'desktop-preflight.json').write_text(
            json.dumps(result['desktop'], indent=2) + '\n', encoding='utf-8')

        result['stage'] = 'signed-audio-endpoint'
        result_path.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        audio_evidence = output / 'audio'
        command = ['pwsh', '-NoLogo', '-NoProfile', '-NonInteractive', '-File',
                   str(HERE / 'prepare_audio.ps1'), '-EvidenceRoot', str(audio_evidence)]
        completed = subprocess.run(command, check=False, timeout=300, capture_output=True, text=True)
        (output / 'audio-prepare.stdout.log').write_text(completed.stdout, encoding='utf-8')
        (output / 'audio-prepare.stderr.log').write_text(completed.stderr, encoding='utf-8')
        if completed.returncode:
            raise RuntimeError(f'签名音频准备失败，PowerShell exit={completed.returncode}')
        audio_result = json.loads((audio_evidence / 'result.json').read_text(encoding='utf-8-sig'))
        if audio_result.get('status') != 'passed':
            raise RuntimeError('真实音频端点、签名或默认设备检查未通过')

        result['stage'] = 'fixed-ocr-download-and-install'
        result_path.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        lock_path = HERE / 'ocr-sources.json'
        lock = json.loads(lock_path.read_text(encoding='utf-8'))
        (output / 'ocr-sources.json').write_bytes(lock_path.read_bytes())
        installer = tools / 'tesseract-ocr-setup.exe'
        tess_source = tools / 'tesseract-source.tar.gz'
        lept_source = tools / 'leptonica-source.tar.gz'
        model = tools / 'eng.traineddata'
        files = {}
        files['installer'] = fetch(lock['installer']['url'], installer,
                                   lock['installer']['size'], lock['installer']['sha256'])
        files['tesseract_source'] = fetch(lock['installer']['source_url'], tess_source,
                                          lock['installer']['source_size'], lock['installer']['source_sha256'])
        files['leptonica_source'] = fetch(lock['leptonica']['source_url'], lept_source,
                                         lock['leptonica']['source_size'], lock['leptonica']['source_sha256'])
        files['english_model'] = fetch(lock['english_model']['url'], model,
                                       lock['english_model']['size'], lock['english_model']['sha256'])
        sources = output / 'sources'
        sources.mkdir()
        shutil.copy2(tess_source, sources / 'tesseract-5.5.0-source.tar.gz')
        shutil.copy2(lept_source, sources / 'leptonica-1.85.0-source.tar.gz')
        shutil.copy2(model, sources / 'tessdata-fast-eng.traineddata')
        licenses = {}
        licenses['tesseract'] = extract_pinned_license(
            tess_source, lock['installer']['license_member'], output / 'licenses/tesseract-LICENSE',
            lock['installer']['license_sha256'])
        licenses['leptonica'] = extract_pinned_license(
            lept_source, lock['leptonica']['license_member'], output / 'licenses/leptonica-license.txt',
            lock['leptonica']['license_sha256'])
        license_file = tools / 'tessdata-fast-LICENSE'
        files['english_model_license'] = fetch(lock['english_model']['license_url'], license_file,
                                               lock['english_model']['license_size'],
                                               lock['english_model']['license_sha256'])
        shutil.copy2(license_file, output / 'licenses/tessdata-fast-LICENSE')
        licenses['english_model'] = {'source_url': lock['english_model']['license_url'],
                                     'sha256': digest(license_file), 'size': license_file.stat().st_size}
        result['ocr_downloads'] = files
        result['ocr_licenses'] = licenses
        (output / 'download-manifest.json').write_text(
            json.dumps({'schema_version': 1, 'downloads': files, 'licenses': result['ocr_licenses']},
                       indent=2) + '\n', encoding='utf-8')
        notices = (HERE / 'THIRD-PARTY-NOTICES.md').read_text(encoding='utf-8')
        (output / 'THIRD-PARTY-NOTICES.md').write_text(notices, encoding='utf-8')

        install_dir = tools / 'tesseract-5.5.0'
        if install_dir.exists():
            raise RuntimeError('固定 OCR 安装目录已存在，拒绝复用未知旧安装')
        completed = subprocess.run([str(installer), '/S', '/D=' + str(install_dir)],
                                   check=False, timeout=180, capture_output=True, text=True)
        (output / 'tesseract-installer.stdout.log').write_text(completed.stdout, encoding='utf-8')
        (output / 'tesseract-installer.stderr.log').write_text(completed.stderr, encoding='utf-8')
        if completed.returncode:
            raise RuntimeError(f'固定 OCR 安装器失败，exit={completed.returncode}')
        executables = [path for path in install_dir.rglob('tesseract.exe') if path.is_file()]
        if len(executables) != 1:
            raise RuntimeError(f'固定 OCR 安装后没有唯一 tesseract.exe：{len(executables)}')
        executable = executables[0].resolve()
        tessdata = executable.parent / 'tessdata'
        tessdata.mkdir(parents=True, exist_ok=True)
        shutil.copy2(model, tessdata / 'eng.traineddata')
        version = subprocess.run([str(executable), '--version'], check=True, timeout=20,
                                  capture_output=True, text=True)
        languages = subprocess.run([str(executable), '--list-langs'], check=True, timeout=20,
                                   capture_output=True, text=True)
        first_line = (version.stdout or version.stderr).splitlines()[0].strip()
        if not first_line.startswith('tesseract 5.5.0') or 'eng' not in languages.stdout.split():
            raise RuntimeError('固定 OCR 版本或英语模型验证失败')
        manifest = {'schema_version': 1, 'version': first_line,
                    'executable': str(executable), 'executable_sha256': digest(executable),
                    'english_model_sha256': digest(tessdata / 'eng.traineddata'),
                    'languages': [line.strip() for line in languages.stdout.splitlines()[1:] if line.strip()],
                    'source_sha': result['source_sha'], 'run_id': result['run_id'],
                    'run_attempt': result['run_attempt']}
        tooling_manifest = output / 'tooling-manifest.json'
        tooling_manifest.write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
        result.update(status='passed', stage='complete', tooling_manifest=str(tooling_manifest),
                      tesseract_version=first_line, tesseract_sha256=manifest['executable_sha256'],
                      english_model_sha256=manifest['english_model_sha256'])
    except Exception as error:
        result['status'] = 'failed'
        result['error'] = str(error)
        (output / 'failure.txt').write_text(repr(error) + '\n', encoding='utf-8')
        raise
    finally:
        result['finished_utc'] = datetime.now(timezone.utc).isoformat()
        result_path.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        manifest = []
        for path in sorted(output.rglob('*')):
            if path.is_file() and path.name != 'preparation-manifest.json':
                manifest.append({'path': path.relative_to(output).as_posix(),
                                 'size': path.stat().st_size, 'sha256': digest(path)})
        (output / 'preparation-manifest.json').write_text(
            json.dumps({'source_sha': result['source_sha'], 'run_id': result['run_id'],
                        'run_attempt': result['run_attempt'], 'files': manifest}, indent=2) + '\n',
            encoding='utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--tools-root', required=True, type=Path)
    run(parser.parse_args())


if __name__ == '__main__':
    main()
