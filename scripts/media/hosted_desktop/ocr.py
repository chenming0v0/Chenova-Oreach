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
