# SPDX-License-Identifier: AGPL-3.0-only
"""复用同次 hosted Windows 的真实 client/Sunshine 包及桌面准备，封存缓存重启证据。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from cached_restart_evidence import ROOT, bindings, identity, sha, verify_native
from client_stream_exports import check_library, require_hosted

sys.path.insert(0, str(ROOT / 'scripts/media'))
from prepare_interactive import verify
from source_lock import load_lock
sys.path.insert(0, str(ROOT / 'tests/media/transport'))
from cloud_evidence import checksums


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def inputs(args, *, full=False):
    source = identity()
    root = args.inputs.resolve()
    client = root / 'clients'
    host = root / 'host-bundle'
    install = root / 'install/resources/media/sunshine'
    records = {}
    for name, bundle in (('client', client), ('host', host), ('sunshine', install)):
        if full:
            verify(bundle)
        info = read(bundle / 'BUILD-INFO.json')
        if (info.get('status') != 'built' or info.get('lock_sha256') != load_lock()['_sha256']
                or any(str(info.get(key)) != value for key, value in source.items())):
            raise ValueError(name + '产物不是同 SHA/run/attempt/lock 的成功构建')
        if name == 'client' and info.get('checked_out_sha') != source['source_sha']:
            raise ValueError('client producer 检出 SHA 不符')
        records[name] = {file: sha(bundle / file) for file in ('BUILD-INFO.json', 'SHA256SUMS')}
    preparation = args.preparation.resolve() / 'preparation.json'
    prepared = read(preparation)
    if (prepared.get('status') != 'passed'
            or any(str(prepared.get(key)) != value for key, value in source.items())):
        raise ValueError('真实 hosted 桌面/音频准备未通过或来源不符')
    library, sunshine = client / 'native/oreach_media_client.dll', install / 'sunshine.exe'
    expected = bindings(library, sunshine)
    return library, sunshine, {'native': expected, 'bundles': records, 'preparation_sha256': sha(preparation)}


def validate_result(args):
    output = args.output.resolve()
    _, _, expected = inputs(args)
    record = read(output / 'results.json')
    if record.get('status') != 'passed' or record.get('exit_code') != 0 or record.get('inputs') != expected:
        raise ValueError('缓存重启执行失败、未执行或运行输入不匹配')
    raw = output / 'evidence.json'
    if record.get('evidence_sha256') != sha(raw):
        raise ValueError('实际 native 结果摘要不符')
    result = verify_native(read(raw), expected['native'])
    manifest = {}
    for line in (output / 'SHA256SUMS').read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ', 1)
        if name in manifest:
            raise ValueError('归档摘要条目重复')
        manifest[name] = digest
    actual = {path.relative_to(output).as_posix(): sha(path) for path in output.rglob('*')
              if path.is_file() and path.name != 'SHA256SUMS'}
    if manifest != actual:
        raise ValueError('缓存重启公开归档文件集合/hash不符')
    return result


def run(args):
    require_hosted()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    result = {**identity(), 'status': 'failed', 'exit_code': None,
              'kind': 'real-native-https-cached-restart', 'platform_decode_present': False}
    raw = None
    try:
        checkout = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
        if checkout != result['source_sha']:
            raise ValueError('真实驱动源码与事件 SHA 不一致')
        library, sunshine, source = inputs(args, full=True)
        result['inputs'] = source
        private = args.private.resolve()
        if not private.is_relative_to(Path(os.environ['RUNNER_TEMP']).resolve()):
            raise ValueError('私有身份必须位于本次 runner 临时目录')
        private.mkdir(parents=True, exist_ok=False)
        raw = private / 'run'
        with os.add_dll_directory(str(library.parent)):
            result['private_exports'] = check_library(library)
        command = [sys.executable, '-B', str(ROOT / 'tests/media/protocol/cached_restart_native.py'),
                   '--library', str(library), '--sunshine', str(sunshine), '--output', str(raw),
                   '--source-sha', result['source_sha']]
        result['command'] = command
        env = dict(os.environ, PATH=str(library.parent) + os.pathsep + os.environ['PATH'])
        with (private / 'native.log').open('w', encoding='utf-8') as log:
            process = subprocess.run(command, cwd=ROOT, env=env, stdout=log,
                                     stderr=subprocess.STDOUT, timeout=300)
        result['exit_code'] = process.returncode
        if process.returncode:
            raise RuntimeError('真实 native/HTTPS 双重启失败，公开结果见 evidence.json')
        result['verified'] = verify_native(read(raw / 'evidence.json'), source['native'])
        result['status'] = 'passed'
    except Exception as error:
        result['error'] = str(error)
        raise
    finally:
        # 仅复制确定的公开结果；原始日志、PIN与host身份文件均在RUNNER_TEMP中。
        if raw is not None and (raw / 'evidence.json').is_file():
            shutil.copy2(raw / 'evidence.json', output / 'evidence.json')
            result['evidence_sha256'] = sha(output / 'evidence.json')
        (output / 'results.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        (output / 'collection-state.json').write_text(json.dumps({**identity(), 'status': result['status']}) + '\n', encoding='utf-8')
        checksums(output)
    return validate_result(args)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('run', 'verify'))
    for name in ('inputs', 'preparation', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--private', type=Path)
    args = parser.parse_args()
    if args.command == 'run' and args.private is None:
        parser.error('run需要独立--private目录')
    print(json.dumps(run(args) if args.command == 'run' else validate_result(args), indent=2))
