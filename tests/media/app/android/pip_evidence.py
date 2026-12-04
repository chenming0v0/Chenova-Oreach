#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""系统 PiP 的实际双端归档合同；静态与 mock 验证不产生此处的运行成功结果。"""
import hashlib
import json
from pathlib import Path
import re
import uuid

from formal_evidence import Archive, context, require, source_manifest as formal_source_manifest
from volume_evidence import BINDING_ARGS, binding

CASES = {'realSystemPipControl': 'control', 'realSystemPipWatch': 'watch'}
STAGES = ('before', 'pip', 'restored', 'rotated', 'fullscreen-pip')
IDENTITY = ('surface_id', 'native_owner', 'session_serial', 'view_identity', 'surface_identity')


def source_manifest(root, environment, app_apk, test_apk):
    root = Path(root)
    result = formal_source_manifest(root, environment['GITHUB_SHA'], app_apk, test_apk)
    result.update(run_id=environment['GITHUB_RUN_ID'], run_attempt=environment['GITHUB_RUN_ATTEMPT'])
    names = ['tests/media/app/android/' + name for name in
             ('pip_pair.py', 'pip_network.py', 'pip_evidence.py', 'test_pip_pair.py', 'test_pip_network.py', 'test_pip_evidence.py')]
    names += ['androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/' + name for name in
              ('MainActivity.kt', 'media/AndroidPipOwner.kt', 'media/AndroidPipSurface.kt', 'media/AndroidPipWindow.kt', 'media/AndroidMediaPort.kt')]
    names += ['androidApp/src/main/AndroidManifest.xml', 'engine/core/src/control_plane/material.rs',
              'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/domain/Routes.kt']
    result['files'].update({name: hashlib.sha256((root / name).read_bytes()).hexdigest() for name in names})
    binding(result)
    return result


def junit_passed(path):
    text = Path(path).read_text(errors='replace')
    return bool(re.search(r'^OK \(1 test\)', text, re.M)) and not re.search(
        r'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=|'
        r'INSTRUMENTATION_STATUS_CODE:\s*-(?:3|4)\b|AssumptionFailure|Test ignored', text)


def validate_header(document, case, attempt, expected, status):
    uuid.UUID(attempt)
    require(document['case'] == CASES[case] and document['attempt'] == attempt, 'PiP case/attempt mismatch')
    require(document['binding'] == expected, 'PiP source/run/APK binding mismatch')
    require(document['status'] == status, 'PiP status mismatch')


def validate_documents(host, client, ready, *, case, attempt, expected):
    for doc, status in ((host, 'passed'), (client, 'passed'), (ready, 'ready')):
        validate_header(doc, case, attempt, expected, status)
    require(host['sdk'] >= 34 and client['sdk'] >= 26, 'PiP SDK requirement not met')
    require(client['activity'] == 'io.github.chenming0v0.oreach.android.MainActivity', 'PiP did not use actual MainActivity')
    hctx, cctx = host['context'], client['context']
    context(hctx, 'host'); context(cctx, 'client')
    require(hctx['session_id'] == cctx['session_id'] and hctx == ready['context'], 'PiP cross-peer session mismatch')
    require(host['client'] == client and host['host_capture_released'] is True, 'PiP host did not confirm client release')
    require(host['capture_id'] > 0 and host['audio_captured'] >= 48_000, 'PiP missing actual capture/audio source')
    for key in IDENTITY[:3]:
        require(int(client[key]) > 0, 'PiP missing owner identity: ' + key)
    samples = client['samples']
    require([s['stage'] for s in samples] == list(STAGES), 'PiP stages missing or reordered')
    previous_frame = previous_presented = -1
    for sample in samples:
        require(sample['source'] == 'client_rendered_pixels' and sample['nonce'] == attempt, 'PiP pixels belong to another attempt')
        require(sample['context'] == cctx and all(sample[key] == client[key] for key in IDENTITY), 'PiP owner changed between stages')
        require(all(sample[key] is True for key in ('same_activity', 'same_surface', 'same_native_owner')), 'PiP recreated native owner')
        require(sample['frame'] > previous_frame and sample['presented'] > max(0, previous_presented), 'PiP stopped returning frames')
        previous_frame, previous_presented = sample['frame'], sample['presented']
    controlling = CASES[case] == 'control'
    require(client['input_before'] is controlling and client['input_restored_to'] is controlling, 'PiP changed user input preference')
    for key in ('pip_input_disabled', 'mapper_released', 'pointer_capture_released', 'fullscreen_retained',
                'system_callback_entered', 'system_callback_restored'):
        require(client[key] is True, 'PiP runtime check failed: ' + key)
    require(client['volume_before'] == client['volume_restored'] == 43, 'PiP changed session volume')
    for key in ('closed', 'surface_removed', 'rust_authorization_revoked', 'old_action_rejected'):
        require(client['release'][key] is True, 'PiP release failed: ' + key)
    probes = [('input_down', True), ('fullscreen_input_down', True)] if controlling else []
    probes.extend((('input_released', False), ('fullscreen_input_released', False)))
    for key, pressed in probes:
        probe = client[key]
        require(probe['attempt'] == attempt and probe['id'] and probe['source'] == 'AccessibilityInputBridge' and
                probe['pressed'] is pressed and probe['active'] is True, 'PiP remote input probe mismatch')
        require(all(probe[field] == hctx[field] for field in hctx), 'PiP input probe changed host owner')
    if controlling:
        require(len({client[key]['id'] for key, _ in probes}) == 4, 'PiP reused input probe')
    return {'status': 'passed', 'case': case, 'attempt': attempt, 'binding': expected, 'activity': 'MainActivity', 'stages': list(STAGES)}


def fixture(archive, name):
    member = archive.members['files/media-fixture/' + name]
    require(0 < member.size <= 32 * 1024 * 1024, 'invalid PiP fixture size')
    return json.loads(archive.tar.extractfile(member).read())


def validate_archives(host_path, client_path, attempts, *, case, source, network):
    require(len(attempts) == 1, 'PiP case requires exactly one client attempt')
    attempt, expected = attempts[0], binding(source)
    host, client = Archive(host_path), Archive(client_path)
    try:
        h = host.json(f'system-pip-host-{attempt}.json')
        c = client.json(f'system-pip-client-{attempt}.json')
        ready = fixture(host, 'pip-host-ready.json')
        require(ready == fixture(client, 'pip-host-ready.json'), 'PiP ready transfer differs')
        require(c == fixture(host, 'pip-client-released.json') == fixture(client, 'pip-client-released.json'), 'PiP release transfer differs')
        request = fixture(host, 'request-ready.json')
        validate_header(request, case, attempt, expected, 'running')
        require(request['device_id'] == fixture(host, 'identity.json')['device_id'], 'PiP request target changed')
        for peer, ctx in ((client, h['context']), (host, c['context'])):
            identity = fixture(peer, 'identity.json')
            require(ctx['peer_public_key'] == identity['public_key'] and ctx['peer_device_id'] == identity['device_id'], 'PiP peer identity mismatch')
        definition = fixture(host, 'fixture.json')
        require(definition == fixture(client, 'fixture.json') and definition['nonce'] == definition['attempt'] == attempt,
                'PiP fixture is not from this session')
        probe = fixture(client, 'pip-network-client.json')
        validate_header(probe, case, attempt, expected, 'network-ready')
        require(probe == fixture(client, 'pip-network-ready.json') == c['network'] == network['probe'], 'PiP network probe mismatch')
        require(network['status'] == 'configured' and network['cleanup_errors'] == [] and network['mappings'], 'PiP dynamic route was not configured/cleaned')
        require(all(m['guest_ip'] == probe['bind_ip'] and m['uid'] == probe['uid'] and
                    0 < m['guest_port'] <= 65535 and 0 < m['runner_port'] <= 65535 for m in network['mappings']),
                'PiP route differs from formal socket owner')
        result = validate_documents(h, c, ready, case=case, attempt=attempt, expected=expected)
        for stage in STAGES:
            client.png(f'pip-{stage}-{attempt}.png')
        probe_keys = ('input_released', 'fullscreen_input_released')
        if CASES[case] == 'control':
            probe_keys += ('input_down', 'fullscreen_input_down')
        for key in probe_keys:
            probe = c[key]
            require(probe == host.json(f"formal-probe-{attempt}-{probe['id']}.json"), 'PiP host input probe differs')
        return result
    finally:
        host.close(); client.close()


def validate_run(root, status, *, case, environment, app_apk, test_apk):
    root = Path(root)
    require(isinstance(status, dict) and status['status'] == 'passed' and status['case'] == case, 'PiP run did not pass')
    require(status['audio_requested'] is True and status['view_only'] is (CASES[case] == 'watch'), 'PiP run flags mismatch')
    require(status['test_error'] is None and status['collection_errors'] == [] and
            status['secret_values_redacted_before_hashing'] is True, 'PiP test/collection failure')
    require(status['client_instrumentation_files'] == ['client-0-instrumentation.txt'], 'PiP client count mismatch')
    for name in ('host-instrumentation.txt', 'client-0-instrumentation.txt'):
        require(junit_passed(root / name), 'PiP raw JUnit output failed or skipped: ' + name)
    for name in ('host-identity', 'client-identity', 'host-system', 'client-0'):
        require(status['collection_exit_codes']['instrumentation_' + name] == 0, 'PiP process did not exit normally')
    source = json.loads((root / 'pip-source.json').read_text(encoding='utf-8'))
    require(source == source_manifest(Path(__file__).resolve().parents[4], environment, app_apk, test_apk), 'PiP source/APK manifest changed')
    network = json.loads((root / 'pip-network.json').read_text(encoding='utf-8'))
    validated = validate_archives(root / 'host-files.tar', root / 'client-files.tar', status['client_attempts'], case=case, source=source, network=network)
    require(validated == status['pip_validation'] == json.loads((root / 'pip-validation.json').read_text(encoding='utf-8')), 'PiP validation result differs')
    return validated
