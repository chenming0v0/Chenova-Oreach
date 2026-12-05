#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""真实双端音量的归档合同；只读取现场证据，不生成媒体或授权。"""
import hashlib
import json
from pathlib import Path
import re

from formal_evidence import Archive, CLIENT_STEPS, HOST_STEPS, context, ordered_steps, require
from formal_evidence import source_manifest as formal_source_manifest

CASES = {
    'realSessionVolumeControl': (True, False),
    'realSessionVolumeViewOnly': (True, True),
    'realSessionVolumeNoAudio': (False, False),
}
BINDING_ARGS = {
    'source_sha': 'sourceSha', 'run_id': 'runId', 'run_attempt': 'runAttempt',
    'app_apk_sha256': 'appApkSha256', 'test_apk_sha256': 'testApkSha256',
}
INPUT_KEYS = ('absolute_mouse', 'relative_mouse', 'mouse_buttons', 'scroll', 'raw_keyboard',
              'text', 'touch', 'global_back', 'global_home')


def source_manifest(root, environment, app_apk, test_apk):
    root = Path(root)
    result = formal_source_manifest(root, environment['GITHUB_SHA'], app_apk, test_apk)
    result.update(run_id=environment['GITHUB_RUN_ID'], run_attempt=environment['GITHUB_RUN_ATTEMPT'])
    names = ['tests/media/app/android/' + name for name in
             ('volume_pair.py', 'volume_evidence.py', 'test_volume_pair.py', 'test_volume_evidence.py')]
    names += ['androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/' + name for name in
              ('AndroidMediaPort.kt', 'MediaBindings.kt', 'ClientPlaybackVolume.kt', 'MediaState.kt')]
    names += ['engine/client/android/java/io/github/chenming0v0/oreach/media/client/' + name for name in
              ('AudioOutput.java', 'SessionAudioOutput.java', 'NativeBridge.java')]
    result['files'].update({name: hashlib.sha256((root / name).read_bytes()).hexdigest() for name in names})
    binding(result)
    return result


def binding(source):
    value = {key: source[key] for key in BINDING_ARGS}
    require(bool(re.fullmatch(r'[0-9a-f]{40}', value['source_sha'])), 'invalid source SHA')
    for key in ('app_apk_sha256', 'test_apk_sha256'):
        require(bool(re.fullmatch(r'[0-9a-f]{64}', value[key])), 'invalid APK hash')
    for key in ('run_id', 'run_attempt'):
        require(isinstance(value[key], str) and value[key].isdigit() and int(value[key]) > 0, 'invalid run binding')
    return value


def validate_header(document, case, attempt, expected_binding, status):
    audio, view_only = CASES[case]
    require(document['schema_version'] == 1 and document['case'] == case, 'wrong volume case/schema')
    require(document['attempt'] == attempt, 'wrong volume attempt')
    require(document['audio_expected'] is audio and document['view_only'] is view_only, 'wrong volume capabilities')
    require(document['binding'] == expected_binding, 'volume source/run/APK binding mismatch')
    require(document['status'] == status, 'volume terminal status mismatch')


def _ui(document, host):
    ui, ctx = document['ui'], document['context']
    ordered_steps(ui, HOST_STEPS if host else CLIENT_STEPS[:7])
    operations = ui['operations']
    if host:
        require(any(op['operation'] == 'join_same_account' and op.get('session_id') == ctx['session_id']
                    for op in operations), 'host did not automatically join this session')
    else:
        require(any(op['operation'] == 'connect' for op in operations), 'missing actual UI connect')
        require(any(route['route_id'] == ctx['route_id'] and route['profile_id'] == ctx['profile_id'] and
                    route['grant'] == 'media_session' and route['target_device_id'] == ctx['peer_device_id']
                    for op in operations if op['operation'] == 'routes' for route in op['available']), 'route not discovered through UI')
        options = [s for s in ui['surface_options'] if s['session_id'] == ctx['session_id']]
        require(bool(options) and all(int(s['generation']) == int(ctx['authorization_generation']) for s in options),
                'surface authorization generation mismatch')


def validate_documents(host, client, ready, *, case, attempt, expected_binding):
    audio, view_only = CASES[case]
    for doc, status in ((host, 'passed'), (client, 'passed'), (ready, 'ready')):
        validate_header(doc, case, attempt, expected_binding, status)
    hctx, cctx = host['context'], client['context']
    context(hctx, 'host'); context(cctx, 'client')
    for document in (host, client):
        ctx, snapshot = document['context'], document['snapshot_context']
        require(snapshot['session_id'] == ctx['session_id'] and int(snapshot['media_id']) == int(ctx['media_id']) and
                int(snapshot['generation']) == int(ctx['generation']) == int(ctx['authorization_generation']),
                'snapshot media target/authorization generation mismatch')
    require(int(host['snapshot_context']['wire_media_id']) == int(client['snapshot_context']['wire_media_id']) > 0,
            'host/client wire media mismatch')
    require(hctx['session_id'] == cctx['session_id'] and
            int(hctx['authorization_generation']) == int(cctx['authorization_generation']), 'cross-peer session/generation mismatch')
    require(hctx['peer_public_key'] != cctx['peer_public_key'], 'host/client identity collision')
    require(client['host_context'] == hctx and ready['context'] == hctx, 'transferred host context mismatch')
    require(host['ready'] == ready and host['client_release'] == client, 'volume handshake evidence differs')
    _ui(host, True); _ui(client, False)
    require(host['capture_id'] == ready['capture_id'] > 0, 'missing actual capture')
    consent = host['consent']
    require(ready['consent'] == consent and consent['sdk'] >= 34, 'host consent mismatch')
    require(consent['audio_requested'] is audio and consent['audio_capture'] is audio, 'host audio capability mismatch')
    require(consent['input_available'] is (not view_only), 'host input capability mismatch')
    if not view_only:
        require(consent['input_mappable'] is True and consent['capture_width'] == consent['display_width'] > 0 and
                consent['capture_height'] == consent['display_height'] > 0, 'host control geometry mismatch')
    offer = client['offer']
    require(offer['session_id'] == cctx['session_id'] and
            int(offer['generation']) == int(cctx['authorization_generation']), 'offer authorization generation mismatch')
    require(int(offer['media_id']) == int(client['snapshot_context']['wire_media_id']), 'offer wire media mismatch')
    require(('stereo' in offer['audio']['modes']) is audio, 'offer audio capability mismatch')
    require(offer['audio']['system_capture'] is audio, 'offer system capture mismatch')
    flags = [offer['input'][key] for key in INPUT_KEYS]
    require(all(type(flag) is bool for flag in flags) and any(flags) is (not view_only), 'offer input capability mismatch')
    require(client['rust_client_authorized'] is True and client['surface_id'] > 0 and client['first_frame'] > 0,
            'missing real client authorization/surface/frame')
    require(client['default_volume'] == 100, 'wrong initial volume')
    require(client['presented_after'] > client['first_frame'], 'video did not continue')
    samples = client['samples']
    if audio:
        require([s['requested'] for s in samples] == [0, 43, 100], 'missing volume samples')
        previous_played, previous_finished = client['audio_played_before'], 0
        for sample in samples:
            require(sample['context'] == cctx, 'volume sample changed media target/generation')
            require(sample['confirmed'] == sample['requested'] and sample['volume_available'] is True, 'volume not confirmed')
            require(sample['played_after'] > sample['played_before'] >= previous_played, 'audio playback did not advance')
            require(sample['finished_ms'] - sample['started_ms'] >= 1_000 and sample['started_ms'] >= previous_finished,
                    'invalid continuous playback interval')
            previous_played, previous_finished = sample['played_after'], sample['finished_ms']
        require(client['audio_played_after'] >= previous_played, 'final audio counter regressed')
        require(host['audio_captured_after'] >= ready['audio_captured'] >= 48_000 and ready['audio_source'] != 'none',
                'missing real audio capture')
    else:
        require(samples == [] and client['unavailable_rejected'] is True, 'no-audio volume call accepted')
        require(client['audio_played_before'] == client['audio_played_after'] == ready['audio_captured'] == host['audio_captured_after'] == 0
                and ready['audio_source'] == 'none', 'no-audio case produced audio')
    for key in ('stale_media_rejected', 'stale_generation_rejected'):
        require(client[key] is True, 'stale target accepted: ' + key)
    released = client['release']
    for key in ('authorization_released', 'surface_removed', 'closed', 'rust_client_revoked', 'set_volume_rejected'):
        require(released[key] is True, 'client release failed: ' + key)
    require(released['volume_available'] is False and released['volume'] == 100, 'release retained volume capability')
    for key in ('client_release_seen', 'authorization_released', 'closed', 'old_capture_rejected',
                'old_generation_input_rejected', 'ports_released', 'service_stopped'):
        require(host['stop'][key] is True, 'host cleanup failed: ' + key)
    return {'status': 'passed', 'case': case, 'attempt': attempt, 'binding': expected_binding,
            'root': 'PhoneApp', 'audio_expected': audio, 'view_only': view_only}


def validate_archives(host_path, client_path, attempts, *, case, source):
    require(len(attempts) == 1, 'volume scenario requires exactly one client attempt')
    attempt = attempts[0]
    host, client = Archive(host_path), Archive(client_path)
    try:
        h = host.json(f'session-volume-host-{attempt}.json')
        c = client.json(f'session-volume-user-path-{attempt}.json')
        # 两端分别保留实际传输的文档，拒绝归档中残留的上一轮握手。
        def fixture(archive, name):
            item = archive.members['files/media-fixture/' + name]
            require(0 < item.size <= 32 * 1024 * 1024, 'invalid fixture size: ' + name)
            return json.loads(archive.tar.extractfile(item).read())
        ready = fixture(host, 'volume-host-ready.json')
        require(ready == fixture(client, 'volume-host-ready.json'), 'ready transfer differs')
        require(c == fixture(host, 'volume-client-released.json') == fixture(client, 'volume-client-released.json'),
                'release transfer differs')
        request = fixture(host, 'request-ready.json')
        validate_header(request, case, attempt, binding(source), 'running')
        for peer, ctx in ((client, h['context']), (host, c['context'])):
            peer_identity = fixture(peer, 'identity.json')
            require(ctx['peer_public_key'] == peer_identity['public_key'] and ctx['peer_device_id'] == peer_identity['device_id'],
                    'context is not bound to actual peer identity')
        require(request['device_id'] == fixture(host, 'identity.json')['device_id'], 'request target is not actual host')
        return validate_documents(h, c, ready, case=case, attempt=attempt, expected_binding=binding(source))
    finally:
        host.close(); client.close()


def validate_run(root, status, *, case, environment, app_apk, test_apk):
    """suite 再读本轮证据，不能只信 run-status 的 passed 字符串。"""
    root = Path(root)
    audio, view_only = CASES[case]
    require(isinstance(status, dict) and status['status'] == 'passed' and status['case'] == case,
            'volume run did not pass')
    require(status['audio_requested'] is audio and status['view_only'] is view_only, 'volume run flags mismatch')
    require(status['test_error'] is None and status['collection_errors'] == [] and
            status['secret_values_redacted_before_hashing'] is True, 'volume run has collection/test errors')
    require(status['client_instrumentation_files'] == ['client-0-instrumentation.txt'], 'wrong volume client count')
    for name in ('host-identity', 'client-identity', 'host-system', 'client-0'):
        require(status['collection_exit_codes']['instrumentation_' + name] == 0, 'volume process did not exit normally')
    source = json.loads((root / 'volume-source.json').read_text(encoding='utf-8'))
    require(source == source_manifest(Path(__file__).resolve().parents[4], environment, app_apk, test_apk),
            'volume source/APK manifest differs from this job')
    validated = validate_archives(root / 'host-files.tar', root / 'client-files.tar', status['client_attempts'], case=case, source=source)
    require(validated == status['volume_validation'] == json.loads((root / 'volume-validation.json').read_text(encoding='utf-8')),
            'volume validation result differs')
    return validated
