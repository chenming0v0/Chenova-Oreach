# SPDX-License-Identifier: AGPL-3.0-only
"""从已校验的固定 NSIS 归档解包 OCR，避免安装器重写目标目录。"""
import json
from pathlib import Path
import shutil
import subprocess


def extract_ocr(installer, install_dir, output):
    if install_dir.exists():
        raise RuntimeError('固定 OCR 解包目录已存在，拒绝复用未知旧文件')
    extractor = shutil.which('7z')
    if not extractor:
        raise RuntimeError('云端 Windows 镜像缺少 7-Zip，无法解包固定 OCR')
    command = [extractor, 'x', '-y', '-o' + str(install_dir), str(installer)]
    completed = subprocess.run(command, check=False, timeout=180,
                               capture_output=True, text=True)
    (output / 'tesseract-extraction.stdout.log').write_text(completed.stdout, encoding='utf-8')
    (output / 'tesseract-extraction.stderr.log').write_text(completed.stderr, encoding='utf-8')
    record = {'method': '7zip-nsis-extraction', 'extractor': str(Path(extractor).resolve()),
              'archive': str(installer), 'directory': str(install_dir),
              'returncode': completed.returncode}
    (output / 'tesseract-extraction.json').write_text(
        json.dumps(record, indent=2) + '\n', encoding='utf-8')
    if completed.returncode:
        raise RuntimeError(f'固定 OCR 解包失败，exit={completed.returncode}')
    executables = [path for path in install_dir.rglob('tesseract.exe') if path.is_file()]
    if len(executables) != 1:
        raise RuntimeError(f'固定 OCR 解包后没有唯一 tesseract.exe：{len(executables)}')
    return executables[0].resolve()


def probe_ocr(executable, tessdata, output):
    """保存真实版本与显式模型目录的输出，失败时也保留诊断。"""
    records = {}
    for name, arguments in (
            ('version', ['--version']),
            ('languages', ['--list-langs', '--tessdata-dir', str(tessdata)])):
        command = [str(executable), *arguments]
        completed = subprocess.run(command, check=False, timeout=20,
                                   capture_output=True, text=True)
        (output / f'tesseract-{name}.stdout.log').write_text(completed.stdout, encoding='utf-8')
        (output / f'tesseract-{name}.stderr.log').write_text(completed.stderr, encoding='utf-8')
        records[name] = {'command': command, 'returncode': completed.returncode,
                         'stdout': completed.stdout, 'stderr': completed.stderr}
        (output / 'tesseract-probes.json').write_text(
            json.dumps(records, indent=2) + '\n', encoding='utf-8')
    if any(record['returncode'] for record in records.values()):
        raise RuntimeError('固定 OCR 版本或语言查询执行失败，详见 tesseract-probes.json')
    version_lines = (records['version']['stdout'] or records['version']['stderr']).splitlines()
    first_line = version_lines[0].strip() if version_lines else ''
    # 上游 configure 使用 git describe，Windows 发布版可带 v 前缀和固定构建日期。
    allowed = {f'tesseract {prefix}5.5.0{suffix}'
               for prefix in ('', 'v') for suffix in ('', '.20241111')}
    languages = [line.strip() for line in records['languages']['stdout'].splitlines()[1:] if line.strip()]
    if first_line not in allowed:
        raise RuntimeError('固定 OCR 版本不匹配：' + repr(first_line))
    if 'eng' not in languages:
        raise RuntimeError('固定 OCR 显式模型目录缺少英语模型，详见 tesseract-probes.json')
    return first_line, languages
