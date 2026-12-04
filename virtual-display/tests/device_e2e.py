# SPDX-License-Identifier: AGPL-3.0-only
"""真实云端系统测试：不在本地执行，不用合成帧代替桌面捕获。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import queue
import subprocess
import threading
import time


def guard():
    if (os.environ.get('GITHUB_ACTIONS') != 'true' or not os.environ.get('GITHUB_RUN_ID')
            or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted'
            or os.environ.get('RUNNER_OS') != 'Windows' or os.environ.get('RUNNER_ARCH') != 'X64'
            or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491'):
        raise RuntimeError('real cloud device required')


class Lease:
    def __init__(self, helper, state, log, mode='lease'):
        self.file = log.open('w', encoding='utf8')
        self.queue = queue.Queue()
        self.process = subprocess.Popen([str(helper), mode, str(state), '800', '600', '30'],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.file,
                                        text=True, encoding='utf8')
        def read():
            for line in self.process.stdout:
                self.file.write(line); self.file.flush(); self.queue.put(line)
            self.queue.put(None)
        self.thread = threading.Thread(target=read, daemon=True); self.thread.start()

    def response(self):
        value = self.queue.get(timeout=60)
        if value is None: raise RuntimeError('helper exited before response')
        return json.loads(value)

    def command(self, text):
        self.process.stdin.write(text + '\n'); self.process.stdin.flush(); return self.response()

    def finish(self, crash=False):
        if crash:
            self.process.kill()
        else:
            self.process.stdin.close()
        code = self.process.wait(timeout=60)
        self.thread.join(timeout=5)
        if not crash and code: raise RuntimeError(f'helper stop failed: {code}')
        self.file.close()
        if not crash and self.response().get('state') != 'restored':
            raise RuntimeError('helper did not confirm restoration')


def run(args):
    guard(); out = args.output.resolve(); out.mkdir(parents=True, exist_ok=True)
    report = {'state': 'failed', 'cases': [], 'media_end_to_end': 'pending_owner_integration'}
    def call(command, name):
        result = subprocess.run(command, capture_output=True, text=True, encoding='utf8', timeout=60)
        (out / (name + '.log')).write_text(result.stdout + result.stderr, encoding='utf8')
        if result.returncode: raise RuntimeError(f'{name} failed: {result.returncode}')
        return json.loads(result.stdout)
    def listing(name): return call([str(args.helper), 'list'], name)['displays']
    def semantic(v):
        fields = ['monitor_device_path', 'x', 'y', 'width', 'height', 'rotation_degrees', 'scale_milli', 'refresh_numerator', 'refresh_denominator']
        return sorted([tuple(d[k] for k in fields) for d in v])
    def restored(before, name):
        for _ in range(60):
            now = listing(name)
            if semantic(now) == semantic(before): return
            time.sleep(.25)
        raise RuntimeError('original topology not restored')
    try:
        before = listing('before')
        if not before: raise RuntimeError('physical desktop required')
        for scenario in ['normal', 'crash']:
            lease = Lease(args.helper, out / 'private-state', out / (scenario + '-helper.log'))
            try:
                active = lease.response()
                if active.get('state') != 'active': raise RuntimeError(str(active))
                display = active['display']; current = listing(scenario + '-active')
                old = [d for d in current if d['monitor_device_path'] != display['monitor_device_path']]
                if len(current) != len(before) + 1 or semantic(old) != semantic(before): raise RuntimeError('existing displays changed')
                for d in old:
                    if d['adapter_luid'] == display['adapter_luid'] and d['source_id'] == display['source_id']:
                        raise RuntimeError('clone source detected')
                report['cases'].append({'case': scenario + '-create-extend', 'status': 'passed', 'actual': active})
                if scenario == 'normal':
                    pixels = call([str(args.pixels), display['display_id'], str(out)], 'pixels')
                    report['cases'].append(pixels)
                    modes = lease.command('modes')
                    (out / 'modes.json').write_text(json.dumps(modes, indent=2), encoding='utf8')
                    alternative = next((m for m in modes if (m['width'], m['height'], m['hz']) != (800, 600, 30) and 24 <= m['hz'] <= 120 and m['width'] <= 1920), None)
                    if not alternative: raise RuntimeError('second supported mode missing')
                    changed = lease.command('resize {width} {height} {hz}'.format(**alternative))
                    if changed.get('state') != 'active': raise RuntimeError(str(changed))
                    resized = listing('resized')
                    if semantic([d for d in resized if d['monitor_device_path'] != display['monitor_device_path']]) != semantic(before):
                        raise RuntimeError('resize changed existing displays')
                    if lease.command('resize 641 481 31').get('state') != 'failed': raise RuntimeError('unsupported mode accepted')
                    if lease.command('status').get('state') != 'active': raise RuntimeError('resize failure destroyed lease')
                    if semantic(listing('after-rejected-resize')) != semantic(resized):
                        raise RuntimeError('unsupported resize changed topology')
                    report['cases'].append({'case': 'supported-resize-and-unsupported-rejection', 'status': 'passed'})
            finally:
                lease.finish(crash=scenario == 'crash')
            if scenario == 'crash':
                time.sleep(2)
                call([str(args.helper), 'recover', str(out / 'private-state')], 'recover')
            restored(before, scenario + '-restored')
            report['cases'].append({'case': scenario + '-remove-restore', 'status': 'passed'})

        super_screen = Lease(args.helper, out / 'private-state', out / 'super-helper.log', mode='super')
        try:
            active = super_screen.response()
            if active.get('state') != 'active' or active.get('mode') != 'super_screen':
                raise RuntimeError(str(active))
            only_display, = listing('super-active')
            identity = only_display['monitor_device_path']
            if identity != active['display']['monitor_device_path'] or any(
                    physical['monitor_device_path'] == identity for physical in before):
                raise RuntimeError('super screen did not replace the prior active outputs')
            if (only_display['x'], only_display['y']) != (0, 0):
                raise RuntimeError('super screen is not at the desktop origin')
        finally:
            super_screen.finish()
        restored(before, 'super-restored')
        report['cases'].append({'case': 'super-remove-restore', 'status': 'passed', 'actual': active})
        report['state'] = 'passed'
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        report['run_id'] = os.environ.get('GITHUB_RUN_ID')
        report['sha'] = os.environ.get('GITHUB_SHA')
        report['attempt'] = os.environ.get('GITHUB_RUN_ATTEMPT')
        report['evidence_hashes'] = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in out.iterdir() if p.is_file()}
        (out / 'device-evidence.json').write_text(json.dumps(report, indent=2), encoding='utf8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    for name in ['helper', 'pixels', 'output']: parser.add_argument('--' + name, type=Path, required=True)
    run(parser.parse_args())
