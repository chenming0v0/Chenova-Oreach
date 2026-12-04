# SPDX-License-Identifier: AGPL-3.0-only
"""首次配置的真实双端证据合同；源码/mock结果不能作为Android运行结果。"""
import hashlib
import json
from pathlib import Path
import re
import sys
import uuid

from formal_evidence import Archive, require, source_manifest as formal_source, validate_archives as validate_formal
from volume_evidence import binding
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'android-client'))
from instrumentation_contract import apk_record, check_test, source_contract

FORMAL_CASE = 'realFormalStreamConfiguration'
STOP_CASE = 'realStreamConfigurationStop'
CASES = (FORMAL_CASE, STOP_CASE)
# 固定产品目录；不能使用证据自报的候选集合来证明不支持。
CANDIDATE_MODES = frozenset((1280, 720, fps) for fps in (30, 60, 90, 120, 144))
UNSUPPORTED_MODE_REASON = '当前仅支持 720p 的候选帧率'
HOST_TESTS = {
    FORMAL_CASE: 'host.StreamConfigurationHostSystemTest#realFormalConfigurationAndRestart',
    STOP_CASE: 'host.StreamConfigurationHostSystemTest#frameworkStopDuringInitialConfiguration',
}
CLIENT_TESTS = {
    FORMAL_CASE: 'StreamConfigurationClientSystemTest#realFormalConfiguredClient',
    STOP_CASE: 'StreamConfigurationClientSystemTest#realConfiguredPeerForRevocation',
}
ROOT = Path(__file__).resolve().parents[4]
PREFIX = 'io.github.chenming0v0.oreach.android.media.'


def source_manifest(root, environment, app_apk, test_apk):
    root = Path(root)
    result = formal_source(root, environment['GITHUB_SHA'], app_apk, test_apk)
    result.update(run_id=environment['GITHUB_RUN_ID'], run_attempt=environment['GITHUB_RUN_ATTEMPT'])
    files = set()
    for area in ('androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media',
                 'androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media',
                 'engine/host/android/java', 'engine/host/android/native', 'engine/client/android/java',
                 'tests/media/app/android', 'tests/media/android-client'):
        files.update(p for p in (root / area).rglob('*') if p.suffix in ('.kt', '.java', '.cpp', '.h', '.py', '.sh'))
    files.update(root / name for name in ('androidApp/proguard-rules.pro',
        'third_party/media/patches/sunshine-android/0001-android-platform-lifecycle.patch'))
    result['files'].update({p.relative_to(root).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(files)})
    result['jni'] = {role: apk_record(path)['jni'] for role, path in (('app', app_apk), ('tests', test_apk))}
    result['tests'] = {case: {side: source_contract(root, (PREFIX + selectors[case],))
                             for side, selectors in (('host', HOST_TESTS), ('client', CLIENT_TESTS))} for case in CASES}
    result['identity_test'] = source_contract(root, (PREFIX + 'app.MediaClientUserPathTest#identity',))
    binding(result)
    return result


def raw_trace(archive, observed):
    identity = observed['capture_trace_id']
    uuid.UUID(identity)
    entries = [json.loads(line) for line in archive.read(f'capture-system-{identity}.jsonl').decode('utf-8').splitlines()]
    require(entries and all(e['trace_id'] == identity for e in entries), 'capture trace identity mismatch')
    require([e['sequence'] for e in entries] == list(range(1, len(entries) + 1)), 'capture trace sequence missing/duplicated')
    require(all(b['monotonic_ns'] >= a['monotonic_ns'] > 0 for a, b in zip(entries, entries[1:])), 'capture trace clocks reversed')
    require(observed['system_trace'] == entries[:len(observed['system_trace'])], 'snapshot differs from actual call trace')
    names = [e['event'] for e in entries]
    for name in ('get_media_projection_call', 'get_media_projection_return', 'create_virtual_display_call',
                 'create_virtual_display_return', 'bootstrap', 'input_paused', 'capture_closed'):
        require(names.count(name) == 1, 'actual call/stage count is not one: ' + name)
    require(names.index('get_media_projection_call') < names.index('get_media_projection_return') < names.index('bootstrap') <
            names.index('create_virtual_display_call') < names.index('create_virtual_display_return') < names.index('input_paused') <
            names.index('capture_closed'), 'capture system call order mismatch')
    projected = entries[names.index('get_media_projection_return')]
    created = entries[names.index('create_virtual_display_return')]
    require(projected['projection_identity'] == observed['projection_identity'], 'Projection object changed')
    require(created['virtual_display_identity'] == observed['initial_virtual_display_identity'] and
            created['virtual_display_id'] == observed['initial_virtual_display_id'], 'VirtualDisplay owner changed')
    bootstrap = entries[names.index('bootstrap')]
    require(bootstrap['configured'] is True and bootstrap['config_revision'] == 1 and bootstrap['stream_accepted'] is False,
            'missing real bootstrap configuration')
    require((bootstrap['width'], bootstrap['height'], bootstrap['fps'], bootstrap['encoder_bitrate_kbps']) == (1280, 720, 30, 8000),
            'bootstrap defaults changed')
    require(bootstrap['encoder_instance'] == observed['bootstrap_encoder_instance'] > 0, 'bootstrap instance mismatch')
    if 'projection_on_stop' in names:
        stop = names.index('projection_on_stop')
        require(not any(e['event'] in ('attached', 'configure_return') for e in entries[stop + 1:]), 'late callback revived stopped capture')
    return entries


def native_trace(log, identity):
    result = []
    for line in log.splitlines():
        if 'OreachStreamTrace' not in line or '{' not in line:
            continue
        entry = json.loads(line[line.index('{'):])
        if entry.get('capture_trace_id') == identity:
            result.append(entry)
    require(len(result) == 1 and result[0]['event'] == 'rtsp_accepted', 'missing/duplicate real RTSP acceptance trace')
    return result[0]


def unsupported_configuration(document):
    require(document['negative_scenario'] == 'unsupported_configuration_keeps_stream', 'wrong S0 negative scenario')
    rejected = document['rejected_preference']
    require(set(rejected) == {'revision', 'width', 'height', 'fps', 'bitrate_kbps', 'quality_preset'} and
            all(type(rejected[k]) is int for k in ('revision', 'width', 'height', 'fps', 'bitrate_kbps')),
            'incomplete rejected preference')
    mode = (rejected['width'], rejected['height'], rejected['fps'])
    require(mode not in CANDIDATE_MODES and mode == (1280, 720, 240), 'rejected mode is not the fixed out-of-catalog request')
    require(rejected == dict(document['requested'], fps=240, quality_preset=None), 'rejected preference differs from actual request')
    require(document['unsupported'] is True and document['unsupported_reason'] == UNSUPPORTED_MODE_REASON,
            'Unsupported is not a finite-catalog rejection')
    require(document['attempt_revision_before'] == document['attempt_revision_after'] > 0 and
            int(document['stream_revision_before']) == int(document['stream_revision_after']) == 1,
            'Unsupported changed the submitted attempt or current stream revision')


def positive_round(host, client, attempt, budget, audio, expected_binding, native_log):
    before = host.json(f'stream-configuration-{attempt}-prepared.json')
    current = host.json(f'stream-configuration-{attempt}-streaming.json')
    closed = host.json(f'stream-configuration-{attempt}-closed.json')
    c = client.json(f'stream-configuration-client-{attempt}.json')
    for document in (before, current, closed, c):
        require(document['attempt'] == attempt and document['binding'] == expected_binding, 'configuration source/attempt mismatch')
    require(c['case'] == FORMAL_CASE and c['status'] == 'passed', 'configuration client did not pass')
    require(before['capture_id'] == current['capture_id'] == closed['capture_id'] > 0, 'capture registry identity changed')
    require(before['capture_trace_id'] == current['capture_trace_id'] == closed['capture_trace_id'], 'capture trace owner changed')
    for key in ('projection_identity', 'virtual_display_identity', 'virtual_display_id'):
        require(before[key] == current[key], 'system owner changed: ' + key)
    for item in (before, current):
        require(item['requested_budget_kbps'] == budget and item['audio_capture'] is audio and item['audio_requested'] is audio,
                'host budget/audio mismatch')
    entries = raw_trace(host, closed)
    names = [e['event'] for e in entries]
    require(names.count('configure_return') == 1 and 'detached' not in names and 'attached' not in names,
            'same-mode configuration recreated encoder/display')
    actual = current['stream']
    require(actual['configured'] is True and actual['stream_accepted'] is True and actual['config_revision'] == 2,
            'configuration was not accepted')
    require((actual['width'], actual['height'], actual['fps']) == (1280, 720, 30), 'wrong actual mode')
    require(actual['encoder_instance'] == current['bootstrap_encoder_instance'] and actual['encoder_name'], 'same-mode encoder changed')
    require(actual['first_idr_pts_us'] > 0 and actual['first_idr_monotonic_ns'] > 0, 'missing actual first IDR')
    require(actual['max_fps_to_encoder'] == 30, 'Surface FPS control mismatch')
    require(0 < actual['encoder_bitrate_kbps'] < budget, 'unadjusted/invalid encoder bitrate')
    rtsp = native_trace(native_log, current['capture_trace_id'])
    require(rtsp['prepare_display_calls'] == 2, 'launch/execute did not prepare idempotently twice')
    for field in ('width', 'height', 'fps', 'config_revision', 'encoder_bitrate_kbps'):
        require(rtsp[field] == actual[field], 'MediaCodec differs from normalized RTSP: ' + field)
    accepted = entries[names.index('configure_return')]
    request = next(e for e in entries if e['event'] == 'configure_request')
    require(request['encoder_bitrate_kbps'] == rtsp['encoder_bitrate_kbps'] == accepted['encoder_bitrate_kbps'],
            'JNI/configure changed the RTSP bitrate')
    hctx, cctx = current['context'], c['context']
    require(hctx['session_id'] == cctx['session_id'] and int(rtsp['media_id']) == int(hctx['media_id']) and
            int(rtsp['generation']) == int(hctx['generation']), 'RTSP/host/client context mismatch')
    require(c['context_after'] == cctx and c['confirmed'] is None and c['unsupported'] is True,
            'Unsupported changed active target/confirmation')
    require(c['surface_before'] == c['surface_after'] > 0 and c['surface_registered'] is True and
            c['presented_after'] > c['presented_before'] > 0, 'Unsupported stopped/replaced current presentation')
    require(c['requested'] == c['submitted_before'] == c['submitted_after'] and
            (c['requested']['width'], c['requested']['height'], c['requested']['fps'], c['requested']['bitrate_kbps']) ==
            (1280, 720, 30, budget), 'frozen client preference mismatch')
    unsupported_configuration(c)
    require(c['next']['bitrate_kbps'] == 8000 and c['next']['revision'] > c['requested']['revision'], 'next preference was not isolated')
    formal = client.json(f'formal-client-{attempt}.json')
    require(formal['context']['session_id'] == cctx['session_id'] and formal['surface_id'] == c['surface_before'], 'configuration not on formal Phone surface')
    stats = formal['stream']['statistics']
    captured = current['statistics']
    if audio:
        require(stats['audio_frames_played'] >= 48_000 and captured['audio_frames_captured'] >= 48_000 and
                captured['audio_source'] == 'system_playback', 'stereo capture/playback did not advance')
    else:
        require(stats['audio_frames_played'] == captured['audio_frames_captured'] == 0 and captured['audio_source'] == 'none',
                'muted stream produced audio')
    return {'attempt': attempt, 'capture_trace_id': current['capture_trace_id'], 'capture_id': current['capture_id'],
            'session_id': hctx['session_id'], 'requested_budget_kbps': budget,
            'encoder_bitrate_kbps': actual['encoder_bitrate_kbps'], 'mode_evidence': current['mode_evidence']}


def validate_archives(host_path, client_path, attempts, *, case, source, audio, native_log):
    expected = binding(source)
    require(case in CASES and len(attempts) == (2 if case == FORMAL_CASE else 1) and len(set(attempts)) == len(attempts),
            'configuration client attempt count mismatch')
    if case == FORMAL_CASE:
        validate_formal(host_path, client_path, attempts)
    host, client = Archive(host_path), Archive(client_path)
    try:
        if case == FORMAL_CASE:
            rounds = [positive_round(host, client, attempt, budget, audio, expected, native_log)
                      for attempt, budget in zip(attempts, (8000, 14000))]
            for key in ('capture_id', 'capture_trace_id', 'session_id'):
                require(len({r[key] for r in rounds}) == 2, 'new approval reused ' + key)
            require(rounds[1]['encoder_bitrate_kbps'] > rounds[0]['encoder_bitrate_kbps'], '14000 budget did not reach encoder')
            return {'status': 'passed', 'case': case, 'binding': expected, 'rounds': rounds,
                    'pending_hardware': ['non-default-mode detach/codec/attach system-stop stages', '120/144 sustained hardware throughput']}
        attempt = attempts[0]
        h = host.json(f'stream-configuration-host-stop-{attempt}.json')
        c = client.json(f'stream-configuration-client-stop-{attempt}.json')
        for doc in (h, c):
            require(doc['attempt'] == attempt and doc['binding'] == expected and doc['case'] == case and doc['status'] == 'passed',
                    'system-stop source/attempt/status mismatch')
        require(h['stage'] == 'input_paused' and h['capture_id'] > 0, 'wrong/unreached system-stop stage')
        names = [e['event'] for e in raw_trace(host, h)]
        require(names.count('projection_stop_call') == names.count('projection_on_stop') == 1 and
                names.index('input_paused') < names.index('projection_stop_call') < names.index('projection_on_stop') < names.index('capture_closed'),
                'real MediaProjection.stop/onStop path not observed')
        require(not any(name in names for name in ('configure_return', 'detached', 'attached')), 'stopped configuration completed')
        require(all(h[key] is True for key in ('closed', 'old_capture_rejected', 'old_input_rejected', 'reconfigure_rejected')),
                'old capture/authorization remained usable')
        require(c['session_id'] == h['context']['session_id'] and
                int(c['authorization_generation']) == int(h['context']['authorization_generation']) and
                c['presented'] == 0 and c['phase'] == 'closed' and c['confirmed'] is None, 'revoked client produced presentation')
        return {'status': 'passed', 'case': case, 'binding': expected, 'attempt': attempt, 'stage': 'input_paused'}
    finally:
        host.close(); client.close()


def validate_run(root, status, *, case, environment, app_apk, test_apk):
    root = Path(root)
    require(status['status'] == 'passed' and status['case'] == case and status['view_only'] is False and
            status['test_error'] is None and status['collection_errors'] == [], 'configuration run/collection failed')
    source = json.loads((root / 'stream-source.json').read_text(encoding='utf-8'))
    require(source == source_manifest(ROOT, environment, app_apk, test_apk), 'configuration source/run/APK/JNI mismatch')
    count = 2 if case == FORMAL_CASE else 1
    for role in ('host', 'client'):
        check_test(root / f'{role}-identity-test.txt', 'app.MediaClientUserPathTest#identity',
                   status['collection_exit_codes'][f'instrumentation_{role}-identity'])
    require(status['client_instrumentation_files'] == [f'client-{i}-instrumentation.txt' for i in range(count)], 'wrong configuration test files')
    check_test(root / 'host-instrumentation.txt', HOST_TESTS[case], status['collection_exit_codes']['instrumentation_host-system'])
    for i in range(count):
        check_test(root / f'client-{i}-instrumentation.txt', CLIENT_TESTS[case], status['collection_exit_codes'][f'instrumentation_client-{i}'])
    result = validate_archives(root / 'host-files.tar', root / 'client-files.tar', status['client_attempts'], case=case,
        source=source, audio=status['audio_requested'], native_log=(root / 'host-logcat.txt').read_text(errors='replace'))
    require(result == status['stream_validation'] == json.loads((root / 'stream-validation.json').read_text()), 'configuration revalidation differs')
    return result
