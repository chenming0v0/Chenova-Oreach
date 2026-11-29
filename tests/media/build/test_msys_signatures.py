# SPDX-License-Identifier: AGPL-3.0-only
"""仅GitHub Windows：实际官方包、篡改包及未受信任签名的端到端验签回归。"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
from archive_io import download, sha256
from msys_tools import logged_run, msys_command, verification_keyring, verify_signature
from provenance import build_info, require_cloud_windows
from source_lock import dump, load_lock


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    require_cloud_windows()
    if os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        parser.error('签名回归仅允许真正GitHub托管Windows')
    args.output.mkdir(parents=True, exist_ok=False)
    result = build_info(load_lock(), 'msys2-signature-regression')
    result.update(passed=False, cases=[])
    try:
        command = msys_command('exec /usr/bin/pacman -Sp --print-format "%l" --nodeps mingw-w64-ucrt-x86_64-binutils')
        urls = subprocess.check_output(command, text=True).strip().splitlines()
        if len(urls) != 1 or not urls[0].startswith('https://'):
            raise ValueError('无法唯一确定官方binutils包')
        with tempfile.TemporaryDirectory(prefix='signature regression ') as directory:
            work = Path(directory)
            payload = work / urls[0].rsplit('/', 1)[1]
            signature = payload.with_suffix(payload.suffix + '.sig')
            download(urls[0], payload); download(urls[0] + '.sig', signature)
            result.update(url=urls[0], payload_sha256=sha256(payload), signature_sha256=sha256(signature))
            with verification_keyring(args.output) as keyring:
                verify_signature(signature, payload, args.output / 'valid', keyring=keyring)
                result['cases'].append('official-valid-accepted')
                tampered = work / 'tampered.pkg.tar.zst'
                shutil.copy2(payload, tampered)
                with tampered.open('r+b') as stream:
                    first = stream.read(1); stream.seek(0); stream.write(bytes([first[0] ^ 1]))
                try:
                    verify_signature(signature, tampered, args.output / 'tampered', keyring=keyring)
                except subprocess.CalledProcessError:
                    log = (args.output / 'tampered' / (tampered.name + '.log')).read_text()
                    if 'BAD signature' not in log:
                        raise RuntimeError('篡改用例没有到达实际密码学验签')
                else:
                    raise RuntimeError('篡改包被错误接受')
                result['cases'].append('tampered-rejected')
                # 自签公钥只导入当前临时快照，不导入ownertrust，不接触系统官方密钥环。
                signer = work / 'untrusted signer'; signer.mkdir()
                untrusted_sig = work / 'untrusted.sig'
                public_key = work / 'untrusted.gpg'
                script = '''set -e
signer=$(/usr/bin/cygpath -au "$1")
keyring=$(/usr/bin/cygpath -au "$2")
payload=$(/usr/bin/cygpath -au "$3")
signature=$(/usr/bin/cygpath -au "$4")
public_key=$(/usr/bin/cygpath -au "$5")
/usr/bin/gpg --homedir "$signer" --batch --pinentry-mode loopback --passphrase '' --quick-generate-key 'Oreach untrusted regression' ed25519 sign 0
/usr/bin/gpg --homedir "$signer" --batch --output "$signature" --detach-sign "$payload"
/usr/bin/gpg --homedir "$signer" --batch --output "$public_key" --export
/usr/bin/gpg --homedir "$keyring" --batch --import "$public_key"
/usr/bin/gpgconf --homedir "$signer" --kill gpg-agent
'''
                logged_run(msys_command(script, signer, keyring, payload, untrusted_sig, public_key),
                           args.output / 'untrusted-setup.log').check_returncode()
                try:
                    verify_signature(untrusted_sig, payload, args.output / 'untrusted', keyring=keyring)
                except (subprocess.CalledProcessError, ValueError):
                    logs = '\n'.join(p.read_text() for p in (args.output / 'untrusted').glob('*.log'))
                    if not any(marker in logs for marker in ('TRUST_UNDEFINED', 'not trusted', 'unknown')):
                        raise RuntimeError('未受信任用例未到达信任判定')
                else:
                    raise RuntimeError('未受信任签名被错误接受')
                result['cases'].append('untrusted-rejected')
        result['passed'] = True
    finally:
        dump(args.output / 'result.json', result)


if __name__ == '__main__':
    main()
