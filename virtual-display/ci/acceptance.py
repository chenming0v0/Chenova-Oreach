# SPDX-License-Identifier: AGPL-3.0-only
"""根据同次云端运行的实际设备证据判断验收；失败与缺证据保持失败。"""
import argparse
import hashlib
import json
import os
from pathlib import Path


def verify(root, run_id, sha, attempt):
    def read(name):
        return json.loads((root / name).read_text(encoding='utf-8-sig'))

    install = read('install-status.json')
    device = read('device/device-evidence.json')
    signature = read('signatures/windows-package-verification.json')
    cloud = read('cloud-device.json')
    for record in [install, device, signature, cloud]:
        if (record.get('run_id'), record.get('sha'), record.get('attempt')) != (run_id, sha, attempt):
            raise ValueError('evidence run/commit/attempt mismatch')
    if install.get('state') != 'passed' or install.get('install') != 'device_binding_and_pixels_passed' or install.get('cleanup') != 'passed':
        raise ValueError('installation/device/cleanup incomplete')
    if signature.get('status') != 'signature_and_catalog_verified' or signature.get('policy') != 'umdf_iddcx_pnp_authenticode':
        raise ValueError('PnP signature policy not verified')
    if (cloud.get('runner_environment') != 'github-hosted' or cloud.get('runner_os') != 'Windows'
            or cloud.get('runner_arch') != 'X64' or not cloud.get('interactive') or not cloud.get('administrator')):
        raise ValueError('hosted interactive administrator evidence missing')
    if device.get('state') != 'passed':
        raise ValueError('device test failed')
    cases = {c.get('case'): c.get('status') for c in device['cases'] if 'case' in c}
    for name in ['normal-create-extend', 'crash-create-extend', 'supported-resize-and-unsupported-rejection',
                 'normal-remove-restore', 'crash-remove-restore', 'super-remove-restore']:
        if cases.get(name) != 'passed':
            raise ValueError('missing actual case: ' + name)
    pixels = next((c for c in device['cases'] if c.get('dxgi_desktop_pixels') == 'passed'), None)
    if not pixels or not pixels.get('nonce') or pixels['virtual_display'] == pixels['physical_display']:
        raise ValueError('two distinct desktop nonce captures missing')
    for name in ['virtual.bmp', 'physical.bmp']:
        path = root / 'device' / name
        if not path.is_file() or path.stat().st_size < 54 or path.read_bytes()[:2] != b'BM':
            raise ValueError('desktop BMP missing: ' + name)
        if hashlib.sha256(path.read_bytes()).hexdigest() != device['evidence_hashes'].get(name):
            raise ValueError('desktop BMP hash mismatch: ' + name)
    for name in ['pnputil-add.log', 'pnputil-delete.log', 'boot-policy.log', 'desktop-before.log', 'setupapi.dev.log']:
        if not (root / name).is_file() or not (root / name).stat().st_size:
            raise ValueError('raw evidence missing: ' + name)
    return {'secure_boot': cloud.get('secure_boot'), 'os_caption': cloud.get('os_caption'),
            'os_build': cloud.get('os_build'), 'nonce': pixels['nonce']}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--evidence', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    result = {k.lower(): os.environ.get(k, '') for k in ['HELPER', 'DRIVER', 'DEVICE', 'REQUESTED']}
    result.update(accepted=False, production_installable=False, phone_media_end_to_end='pending_owner_integration')
    try:
        if not all(result[k] == 'success' for k in ['helper', 'driver', 'device']):
            raise ValueError('build-only or failed/missing device job')
        result['tested_environment'] = verify(args.evidence, os.environ['GITHUB_RUN_ID'], os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ATTEMPT'])
        result['accepted'] = True
    except (ValueError, KeyError, OSError) as error:
        result['error'] = str(error)
    text = json.dumps(result, indent=2) + '\n'
    args.output.write_text(text, encoding='utf8')
    if os.environ.get('GITHUB_STEP_SUMMARY'):
        with open(os.environ['GITHUB_STEP_SUMMARY'], 'a', encoding='utf8') as summary:
            summary.write('Virtual-display evidence:\n```json\n' + text + '```\n')
    print(text)
    if not result['accepted']:
        raise SystemExit('BLOCKED/FAILED: actual installation, extension, pixels and restoration evidence required')


if __name__ == '__main__':
    main()
