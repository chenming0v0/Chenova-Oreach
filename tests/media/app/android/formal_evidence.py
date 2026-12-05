#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""正式 PhoneApp 双轮的离线归档合同；不启动设备、不合成运行结果。"""
import hashlib
import json
from pathlib import Path
import tarfile

CASE = 'formalPhoneAppCaptureInputAndRestart'
EVIDENCE = 'files/media-evidence/app/'
CLIENT_STEPS = ('assist_opened', 'target_entered', 'lookup_opened', 'source_selected',
                'routes_requested', 'route_selected', 'connect_confirmed', 'panel_opened',
                'panel_closed', 'keyboard_opened', 'ime_selected', 'text_sent',
                'keyboard_closed', 'stop_panel_opened', 'stop_clicked')
HOST_STEPS = ('assist_opened', 'host_ready', 'session_joined')


def source_manifest(root, source_sha, app_apk, test_apk):
    """记录实际装配链和本次测试源码，APK另记哈希以便追溯。"""
    root = Path(root)
    files = set()
    for area in ('androidApp/src/debug', 'androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media/app',
                 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/integration',
                 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/session'):
        files.update(p for p in (root / area).rglob('*.kt'))
    for name in ('androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/AndroidRemotePlatform.kt',
                 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/AndroidMediaContent.kt',
                 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/MediaCoordinator.kt',
                 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/client/ClientInputMapper.kt',
                 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/host/AccessibilityInputBridge.kt',
                 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/phone/PhoneShell.kt',
                 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/phone/PhoneModel.kt',
                 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/phone/business/PhoneAssistModals.kt',
                 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/phone/business/PhoneRouteModals.kt',
                 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/AndroidCaptureControls.kt',
                 'tests/media/app/android/cloud_pair.py', 'tests/media/app/android/formal_evidence.py',
                 '.github/workflows/media-control2.yml'):
        files.add(root / name)
    digest = lambda path: hashlib.sha256(Path(path).read_bytes()).hexdigest()
    return {'source_sha': source_sha, 'app_apk_sha256': digest(app_apk), 'test_apk_sha256': digest(test_apk),
            'files': {p.relative_to(root).as_posix(): digest(p) for p in sorted(files)}}


class Archive:
    def __init__(self, path):
        self.tar = tarfile.open(path, 'r:*')
        self.members = {}
        for item in self.tar.getmembers():
            if item.isfile():
                name = item.name.removeprefix('./')
                if name in self.members:
                    raise ValueError(f'duplicate archive member: {name}')
                self.members[name] = item

    def read(self, name):
        member = self.members[EVIDENCE + name]
        if member.size <= 0 or member.size > 32 * 1024 * 1024:
            raise ValueError(f'invalid evidence size: {name}')
        return self.tar.extractfile(member).read()

    def json(self, name):
        return json.loads(self.read(name))

    def png(self, name):
        require('/' not in name and '\\' not in name and self.read(name).startswith(b'\x89PNG\r\n\x1a\n'), 'missing PNG ' + name)

    def close(self):
        self.tar.close()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def ordered_steps(ui, expected):
    require(ui['root'] == 'PhoneApp' and ui['root_composed'] is True, 'formal root not composed')
    require(ui['surface_path'] == 'PhoneApp/UiPhoneRemoteMount/PhoneRemoteScreen/AndroidMediaContent', 'wrong surface path')
    steps = ui['steps']
    require(all(b['monotonic_ms'] >= a['monotonic_ms'] for a, b in zip(steps, steps[1:])), 'UI timestamps reversed')
    names = [step['step'] for step in steps]
    cursor = 0
    for name in expected:
        cursor = names.index(name, cursor) + 1


def context(value, role):
    require(value['role'] == role and value['profile_id'] == 'media75', 'context role/profile mismatch')
    require(all(value[key] for key in ('session_id', 'peer_public_key', 'peer_device_id', 'route_id')), 'incomplete authorized context')
    require(int(value['generation']) > 0 and int(value['media_id']) > 0 and int(value['authorization_generation']) > 0, 'invalid media target')


def java_hash(text):
    value = 0
    for char in text:
        value = (31 * value + ord(char)) & 0xffffffff
    return value - 2**32 if value >= 2**31 else value


def validate_archives(host_path, client_path, attempts):
    require(len(attempts) == 2 and len(set(attempts)) == 2, 'formal scenario requires exactly two client attempts')
    host, client = Archive(host_path), Archive(client_path)
    try:
        rounds = host.json('formal-host-rounds.json')['rounds']
        require(len(rounds) == 2 and [r['attempt'] for r in rounds] == attempts, 'host rounds do not match launched clients')
        require(len({r['context']['session_id'] for r in rounds}) == 2, 'second connection reused session')
        require(len({r['capture_id'] for r in rounds}) == 2, 'second connection reused capture')
        require(len({r['stream']['nonce'] for r in rounds}) == 2, 'second connection reused video nonce')
        for h in rounds:
            attempt = h['attempt']
            require(h == host.json(f'formal-host-{attempt}.json'), 'host round and manifest differ')
            c = client.json(f'formal-client-{attempt}.json')
            require(c['attempt'] == attempt, 'client attempt mismatch')
            context(h['context'], 'host'); context(c['context'], 'client')
            require(h['context']['session_id'] == c['context']['session_id'], 'cross-peer session mismatch')
            require(h['context']['peer_public_key'] != c['context']['peer_public_key'], 'host/client identity collision')
            require(h['capture_id'] > 0, 'missing actual capture')
            consent = h['consent']
            require(consent['sdk'] >= 34 and consent['input_available'] is True and consent['input_mappable'] is True, 'host input unavailable')
            require(consent['capture_width'] == consent['display_width'] > 0 and
                    consent['capture_height'] == consent['display_height'] > 0, 'host display geometry mismatch')
            ordered_steps(h['ui'], HOST_STEPS); ordered_steps(c['ui'], CLIENT_STEPS)
            require(any(op['operation'] == 'join_same_account' and op.get('session_id') == h['context']['session_id']
                        for op in h['ui']['operations']), 'host did not automatically join this session')
            operations = c['ui']['operations']
            require(any(op['operation'] == 'connect' for op in operations), 'no actual UI connect')
            require(any(route['route_id'] == c['context']['route_id'] and route['profile_id'] == 'media75' and
                        route['grant'] == 'media_session' and route['target_device_id'] == c['context']['peer_device_id'] for op in operations if op['operation'] == 'routes'
                        for route in op['available']), 'approved route was not discovered through UI')
            options = [s for s in c['ui']['surface_options'] if s['session_id'] == c['context']['session_id']]
            require(all(s['generation'] == c['context']['authorization_generation'] for s in options), 'surface authorization generation changed')
            flags = [s['native_input'] for s in options]
            first = flags.index(True)
            blocked = flags.index(False, first + 1)
            flags.index(True, blocked + 1)
            require(c['first_frame'] > 0, 'no actual first frame')
            stream = c['stream']
            require(stream == h['stream'] and stream['attempt'] == attempt, 'client observation transfer differs')
            require(stream['source'] == 'client_rendered_pixels' and stream['decode_source'] == 'moonlight_common_c', 'wrong video source')
            samples = stream['samples']
            require(len(samples) >= 3 and samples[-1]['monotonic_ms'] - samples[0]['monotonic_ms'] >= 30_000, 'short video sampling')
            require(all(b['frame_index'] > a['frame_index'] and b['monotonic_ms'] > a['monotonic_ms'] for a, b in zip(samples, samples[1:])), 'stalled video')
            for sample in samples:
                require(sample['nonce'] == stream['nonce'] and sample['source'] == 'client_rendered_pixels', 'video nonce mismatch')
                require(sample['screenshot'].startswith(f'formal-{attempt}-'), 'screenshot belongs to another attempt')
                client.png(sample['screenshot'])
            observation = h['host_observation']
            require(observation['source'] == 'host_application_observation' and observation['nonce'] == stream['nonce'], 'wrong host observation')
            require(observation['clicks'] > 0 and stream['clicks'] > 0 and stream['presented'] >= 60, 'missing live input/video')
            require(observation['text'] == 'media-' + stream['nonce'] and stream['text_hash'] == java_hash(observation['text']), 'text did not return through pixels')
            panel = c['panel']
            require(panel['context'] == c['context'] and panel['surface_id'] == c['surface_id'] > 0, 'panel changed owner context')
            for key in ('mapper_released', 'native_input_disabled', 'same_view', 'same_surface', 'same_owner', 'surface_registered', 'input_restored'):
                require(panel[key] is True, 'panel check failed: ' + key)
            require(panel['presented_after'] > panel['presented_before'], 'panel stopped presentation')
            for phase, pressed in (('down', True), ('released', False)):
                probe = panel[phase]
                require(probe['attempt'] == attempt and probe['pressed'] is pressed and probe['active'] is True and
                        probe['source'] == 'AccessibilityInputBridge', 'remote release probe missing')
                require(all(probe[k] == h['context'][k] for k in h['context']), 'probe changed host context')
                require(probe == host.json(f"formal-probe-{attempt}-{probe['id']}.json"), 'probe transfer differs')
            require(panel['down']['id'] != panel['released']['id'], 'reused release probe')
            client.png(f'formal-panel-{attempt}.png')
            for key in ('ui_stop', 'surface_removed', 'authorization_released', 'root_exited'):
                require(c['stop'][key] is True, 'client stop failed: ' + key)
            require(c['stop']['attempt'] == attempt and c['stop']['id'], 'stop belongs to another attempt')
            for key in ('old_capture_rejected', 'old_generation_input_rejected', 'ports_released', 'service_stopped', 'closed'):
                require(h['stop'][key] is True, 'host stop failed: ' + key)
        return {'root': 'PhoneApp', 'rounds': 2, 'attempts': attempts, 'status': 'passed'}
    finally:
        host.close(); client.close()
