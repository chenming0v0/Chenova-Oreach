# SPDX-License-Identifier: AGPL-3.0-only
"""S1实际双端证据：严格Applied、两次新流、唯一Projection/VD与完整回收。"""
import hashlib
import json
from pathlib import Path
from formal_evidence import Archive, require
from stream_evidence import source_manifest as initial_source, PREFIX
from volume_evidence import binding
from instrumentation_contract import source_contract, check_test

POSITIVE = 'sameApprovalStreamChanges'
PROJECTION_STOP = 'streamChangeProjectionStop'
PHASE_STOP = 'streamChangePhaseStop'
CASES = (POSITIVE, PROJECTION_STOP, PHASE_STOP)
HOST_TESTS = dict(zip(CASES, ('host.StreamChangeHostSystemTest#sameProjectionAndVirtualDisplayAcrossTwoChanges',
    'host.StreamChangeHostSystemTest#frameworkStopDuringPreparedConfiguration', 'host.StreamChangeHostSystemTest#clientStopDuringChange')))
CLIENT_TESTS = dict(zip(CASES, ('CurrentStreamClientSystemTest#sameApprovalChangesTwice',
    'CurrentStreamClientSystemTest#projectionRevocationDuringChange', 'CurrentStreamClientSystemTest#stopDuringChangePhase')))


def source_manifest(root, environment, app_apk, test_apk):
    result = initial_source(root, environment, app_apk, test_apk)
    root = Path(root)
    paths = [*root.glob('engine/host/android/src/*.rs'), *root.glob('engine/client/android/src/*.rs'),
             *root.glob('third_party/media/patches/sunshine-android/*'),
             root / 'engine/host/android/upstream-hashes.json', root / 'engine/host/android/stage_upstream.py']
    result['files'].update({p.relative_to(root).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in paths if p.is_file()})
    result['stream_change_tests'] = {case: {role: source_contract(root, (PREFIX + methods[case],))
        for role, methods in (('host', HOST_TESTS), ('client', CLIENT_TESTS))} for case in CASES}
    return result


def strict_applied(status):
    require(status['schema_version'] == 2 and status['outcome'] == 'applied' and status['phase'] == 'stable', 'not Applied')
    revision = status['to_stream_revision']
    require(revision == status['stream_revision'] == status['applied_revision'] and revision > status['from_stream_revision'], 'wrong applied revision')
    require(status['current_stream_usable'] is True and status['cleanup_pending'] is False and status['remaining_ms'] is None and
            status['error'] is None and status['missing_evidence'] == [], 'Applied has pending/failure state')
    request = status['requested']; observed = status['observed']
    host, decoder, frame = (observed[k] for k in ('host', 'decoder', 'first_presented'))
    require(all(isinstance(v, dict) for v in (host, decoder, frame)), 'Applied lacks real receipts')
    accepted, actual = host['accepted'], host['actual']
    require(all(type(actual[k]) is int and actual[k] > 0 for k in ('width', 'height', 'fps_num', 'fps_den', 'encoder_bitrate_bps')), 'actual output missing')
    require(host['source'] == 'mediacodec_output_format' and host['rtsp_budget_kbps'] == request['bitrate_kbps'], 'wrong host receipt source/budget')
    require(actual['width'] == accepted['width'] == request['width'] and actual['height'] == accepted['height'] == request['height'] and
            actual['fps_num'] == request['fps'] * actual['fps_den'] and accepted['fps'] == request['fps'] and
            actual['encoder_bitrate_bps'] == accepted['encoder_bitrate_bps'] == host['rtsp_encoder_bitrate_kbps'] * 1000,
            'accepted or actual output differs from request/normalized target')
    require(decoder['source'] == 'mediacodec_output_format' and decoder['implementation'] and
            decoder['visible_width'] == actual['width'] and decoder['visible_height'] == actual['height'] and
            decoder['coded_width'] >= decoder['visible_width'] and decoder['coded_height'] >= decoder['visible_height'], 'wrong real decoder dimensions')
    require(all(decoder[k] == frame[k] for k in ('sink_instance', 'decoder_serial', 'frame_index', 'pts_us')) and
            frame['monotonic_us'] > 0, 'first presented is not the observed decoder frame')
    require(host['first_idr_pts_us'] is not None and host['first_idr_pts_us'] > 0, 'missing actual new IDR')
    return host, decoder


def native_events(log):
    return [json.loads(line[line.index('{'):]) for line in log.splitlines() if 'OreachStreamTrace' in line and '{' in line]


def validate_documents(host, client, trace, native, *, case, attempt, expected, audio):
    selected = {POSITIVE: 'positive', PROJECTION_STOP: 'projection_stop', PHASE_STOP: 'phase_stop'}[case]
    for doc in (host, client):
        require(doc['attempt'] == attempt and doc['case'] == selected and doc['binding'] == expected and doc['status'] == 'passed', 'S1 source/attempt/status mismatch')
        require(doc['closed'] is True, 'S1 did not complete Stop')
    require(host['old_capture_rejected'] is True and host['old_input_rejected'] is True and client['surface_removed'] is True, 'S1 stale resources remain')
    hctx, cctx = host['context'], client['context']
    require(hctx['session_id'] == cctx['session_id'] and int(hctx['authorization_generation']) == int(cctx['authorization_generation']), 'cross-peer approval mismatch')
    names = [e['event'] for e in trace]
    for name in ('get_media_projection_call', 'get_media_projection_return', 'create_virtual_display_call', 'create_virtual_display_return', 'capture_closed'):
        require(names.count(name) == 1, 'system object call count differs: ' + name)
    require([e['sequence'] for e in trace] == list(range(1, len(trace)+1)), 'raw capture trace has gaps')
    require(all(b['monotonic_ns'] >= a['monotonic_ns'] > 0 for a, b in zip(trace, trace[1:])), 'capture clocks regressed')
    require(all(e['trace_id'] == host['initial']['capture_trace_id'] for e in trace), 'capture trace owner changed')
    statuses = client['statuses']
    require(statuses, 'no raw S1 status')
    for s in statuses:
        require(s['session_id'] == cctx['session_id'] and int(s['target']['media_id']) == int(cctx['media_id']) and
                int(s['target']['generation']) == int(cctx['generation']), 'status crossed session/target')
    if case != POSITIVE:
        require(not any(s['outcome'] == 'applied' for s in statuses), 'stop was followed by Applied')
        if case == PROJECTION_STOP:
            require(names.count('projection_on_stop') == 1 and names.count('projection_stop_call') == 1, 'missing framework stop')
            stopped = names.index('projection_on_stop')
            require(not any(n in ('attached', 'prepared_configure_return') for n in names[stopped+1:]), 'late attach revived capture')
        else:
            require(any(s['phase'] == host['stop_phase'] for s in statuses), 'requested Stop phase was not reached')
        return {'status': 'passed', 'case': case, 'attempt': attempt, 'binding': expected}
    applied = []
    for s in statuses:
        if s['outcome'] == 'applied' and (not applied or s['request_id'] != applied[-1]['request_id']): applied.append(s)
    require(len(applied) == 2 and applied[0]['request_id'] != applied[1]['request_id'], 'missing two distinct changes')
    require([(s['from_stream_revision'], s['to_stream_revision'], s['requested']['bitrate_kbps']) for s in applied] ==
            [(1, 2, 14000), (2, 3, 8000)], 'not the required same-approval double change')
    receipts = [strict_applied(s) for s in applied]
    require(receipts[0][0]['process_instance'] == receipts[1][0]['process_instance'] and
            receipts[0][0]['session_serial'] < receipts[1][0]['session_serial'] and
            receipts[0][1]['sink_instance'] != receipts[1][1]['sink_instance'], 'old host or sink receipt reused')
    require(client['surface_id'] == client['surface_after'] > 0 and client['context_after'] == cctx, 'Surface/approval replaced')
    if audio: require(client['volume'] == client['volume_after'] == 43, 'volume not preserved')
    captures = host['captures']; require(len(captures) == 3, 'missing actual capture revisions')
    for index, capture in enumerate(captures):
        require(capture['capture_id'] == host['capture_id'] > 0 and capture['virtual_display_creations'] == 1, 'CaptureId/VD replaced')
        for key in ('projection_identity', 'virtual_display_identity', 'virtual_display_id', 'capture_trace_id'):
            require(capture[key] == host['initial'][key], 'capture owner changed: ' + key)
        stream = capture['stream']
        require(stream['config_revision'] == index + 2 and stream['first_idr_pts_us'] > 0, 'missing fresh configuration/IDR')
    for index, status in enumerate(applied):
        receipt = status['observed']['host']; stream = captures[index+1]['stream']
        require(receipt['config_revision'] == stream['config_revision'] and receipt['encoder'] == stream['encoder_name'], 'receipt is not current capture encoder')
        for key, output in (('width','output_width'),('height','output_height'),('fps_num','output_frame-rate'),('encoder_bitrate_bps','output_bitrate')):
            require(receipt['actual'][key] == stream[output], 'receipt differs from actual capture output: ' + key)
        require(receipt['accepted']['encoder_bitrate_bps'] == stream['encoder_bitrate_kbps'] * 1000, 'accepted bitrate differs from capture')
        prepared = next(e for e in native if e.get('event') == 'stream_prepared' and e.get('request_id') == status['request_id'])
        accepted = [e for e in native if e.get('event') == 'rtsp_accepted' and e.get('permit_id') == prepared['permit_id']]
        require(len(accepted) == 1 and accepted[0]['capture_trace_id'] == host['initial']['capture_trace_id'] and
                accepted[0]['rtsp_budget_kbps'] == status['requested']['bitrate_kbps'] and
                accepted[0]['encoder_bitrate_kbps'] == receipt['rtsp_encoder_bitrate_kbps'] and
                accepted[0]['config_revision'] == receipt['config_revision'], 'RTSP raw/normalized evidence mismatch')
    process = receipts[0][0]['process_instance']
    events = [e for e in native if e.get('process_instance') == process]
    allocated = [e for e in events if e['event'] == 'stream_allocated']
    require(len(allocated) == 3 and [e['stream_revision'] for e in allocated] == [1, 2, 3], 'native session allocation mismatch')
    for index, status in enumerate(applied):
        serial = allocated[index]['session_serial']; target = allocated[index+1]
        joined = next(e for e in events if e['event'] == 'stream_threads_joined' and e['session_serial'] == serial)
        removed = next(e for e in events if e['event'] == 'stream_slot_removed' and e['session_serial'] == serial)
        require(events.index(joined) < events.index(removed) < events.index(target), 'native join/slot/alloc order violated')
        finished = [e for e in events if e['event'] == 'stream_finished' and e.get('request_id') == status['request_id']]
        require(len(finished) == 1 and finished[0]['session_serial'] == status['observed']['host']['session_serial'], 'missing host finalize for acknowledged request')
    require(names.count('configure_return') == 1 and names.count('prepared_configure_return') == 2, 'configuration permit use count differs')
    return {'status': 'passed', 'case': case, 'attempt': attempt, 'binding': expected, 'stream_revisions': [1, 2, 3]}


def validate_archives(host_path, client_path, attempts, *, case, source, audio, native_log):
    require(len(attempts) == 1, 'S1 created multiple approvals')
    attempt = attempts[0]; h, c = Archive(host_path), Archive(client_path)
    try:
        host = h.json(f'stream-change-host-{attempt}.json'); client = c.json(f'stream-change-client-{attempt}.json')
        raw = [json.loads(line) for line in c.read(f'stream-change-client-{attempt}.jsonl').decode().splitlines()]
        require(raw == client['statuses'], 'status summary differs from raw JSONL')
        trace = [json.loads(line) for line in h.read('capture-system-' + host['initial']['capture_trace_id'] + '.jsonl').decode().splitlines()]
        return validate_documents(host, client, trace, native_events(native_log), case=case, attempt=attempt, expected=binding(source), audio=audio)
    finally: h.close(); c.close()
