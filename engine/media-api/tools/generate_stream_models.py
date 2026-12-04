# SPDX-License-Identifier: AGPL-3.0-only
"""独立生成流切换v2 DTO/Schema；只处理文件，不调用rustfmt或编译器。"""
import argparse
import copy
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
MODELS = {}


def model(name, fields):
    MODELS[name] = ('struct', fields)


def enum(name, variants):
    MODELS[name] = ('enum', variants.split())


def f(kind, **constraints):
    return kind, constraints


def snake(value):
    return re.sub(r'(?<!^)(?=[A-Z])', '_', value).lower()


def parts(value):
    return (value, {}) if isinstance(value, str) else value


enum('StreamOutcomeV2', 'Idle Pending Applied Unsupported Rejected Failed Stopped')
enum('StreamPhaseV2', 'Stable Validating Preparing PeerPrepared Draining Committing Starting AwaitingReceipts Finalizing Stopping Closed')
enum('StreamErrorStageV2', 'Validate Prepare Drain Commit Start Observe AwaitingReceipts Finalize Stop')
enum('StreamErrorCodeV2', 'PeerStreamChangeUnsupported AdapterUnsupported UnsupportedOptionChange StaleRevision Busy RequestConflict ModeNotSupported AttemptLimit ChangeInProgress SessionStopping ReceiptTimeout Timeout Cancelled Unauthorized PairingFailed CertificateChanged ObservedMismatch NativeFailure TransportClosed SurfaceLost CaptureRevoked MissingEvidence InvalidState')
enum('MissingStreamEvidence', 'HostSessionParameters DecoderOutputDimensions FirstNewFrame')
enum('HostStreamSourceV2', 'SunshineEncoderSession MediacodecOutputFormat')
enum('DecoderOutputSourceV2', 'AvcodecReceiveFrame MediacodecOutputFormat')

model('StreamChangeRequestV2', {
    'schema_version': 'StreamSchemaVersion', 'session_id': f('String', minLength=1, maxLength=128),
    'target': 'MediaTarget', 'request_id': 'StreamRequestId',
    'expected_stream_revision': 'StreamRevision', 'options': 'StreamOptions',
})
model('StreamStatusRequestV2', {
    'schema_version': 'StreamSchemaVersion', 'session_id': f('String', minLength=1, maxLength=128),
    'target': 'MediaTarget', 'request_id': 'Option<StreamRequestId>',
})
model('StreamErrorV2', {
    'code': 'StreamErrorCodeV2', 'stage': 'StreamErrorStageV2',
    'detail': f('String', maxLength=512), 'retryable': 'bool',
})
model('StreamCapabilityV2', {
    'control_version': f('u32', enum=[1, 2]), 'route_epoch_version': f('u32', enum=[1, 2]),
    'can_change_current': 'bool', 'reason': 'Option<StreamErrorCodeV2>',
})
model('EncoderAcceptedV2', {
    'width': f('u32', minimum=1, maximum=32767), 'height': f('u32', minimum=1, maximum=32767),
    'fps': f('u32', minimum=1, maximum=240), 'encoder_bitrate_bps': f('u64', minimum=1),
})
model('EncoderActualV2', {
    'width': 'Option<u32>', 'height': 'Option<u32>', 'fps_num': 'Option<u32>',
    'fps_den': 'Option<u32>', 'encoder_bitrate_bps': 'Option<u64>',
})
model('HostStreamReceiptV2', {
    'source': 'HostStreamSourceV2', 'process_instance': 'StreamRequestId',
    'session_serial': 'StreamRevision', 'config_revision': 'StreamRevision',
    'probe_round': 'Option<u64>', 'encoder': f('String', minLength=1, maxLength=256),
    'backend': f('String', minLength=1, maxLength=256),
    'rtsp_budget_kbps': f('u32', minimum=1), 'rtsp_encoder_bitrate_kbps': f('u32', minimum=1),
    'accepted': 'EncoderAcceptedV2', 'actual': 'EncoderActualV2', 'first_idr_pts_us': 'Option<u64>',
})
model('DecoderOutputV2', {
    'source': 'DecoderOutputSourceV2', 'sink_instance': 'StreamRevision',
    'decoder_serial': 'StreamRevision', 'frame_index': 'u64', 'pts_us': 'u64',
    'coded_width': f('u32', minimum=1, maximum=32767), 'coded_height': f('u32', minimum=1, maximum=32767),
    'visible_width': f('u32', minimum=1, maximum=32767), 'visible_height': f('u32', minimum=1, maximum=32767),
    'implementation': f('String', minLength=1, maxLength=256),
})
model('FirstPresentedV2', {
    'sink_instance': 'StreamRevision', 'decoder_serial': 'StreamRevision',
    'frame_index': 'u64', 'pts_us': 'u64', 'monotonic_us': 'u64',
})
model('MeasuredStreamV2', {
    'stream_revision': 'StreamRevision', 'frames': 'u64', 'window_us': 'StreamRevision',
    'presented_fps': f('f64', minimum=0),
})
model('StreamObservationsV2', {
    'host': 'Option<HostStreamReceiptV2>', 'decoder': 'Option<DecoderOutputV2>',
    'first_presented': 'Option<FirstPresentedV2>', 'measured': 'Option<MeasuredStreamV2>',
})
model('StreamStatusV2', {
    'schema_version': 'StreamSchemaVersion', 'session_id': f('String', minLength=1, maxLength=128),
    'target': 'MediaTarget', 'request_id': 'Option<StreamRequestId>',
    'outcome': 'StreamOutcomeV2', 'phase': 'StreamPhaseV2', 'stream_revision': 'StreamRevision',
    'applied_revision': 'Option<StreamRevision>', 'from_stream_revision': 'Option<StreamRevision>',
    'to_stream_revision': 'Option<StreamRevision>', 'requested': 'Option<StreamOptions>',
    'capability': 'StreamCapabilityV2', 'current_stream_usable': 'bool', 'cleanup_pending': 'bool',
    'remaining_ms': 'Option<u64>', 'observed': 'StreamObservationsV2',
    'missing_evidence': 'Vec<MissingStreamEvidence>', 'error': 'Option<StreamErrorV2>',
})

PRIMITIVES = {
    'String': {'type': 'string'}, 'bool': {'type': 'boolean'},
    'u32': {'type': 'integer', 'minimum': 0, 'maximum': 4294967295},
    'u64': {'type': 'integer', 'minimum': 0, 'maximum': 18446744073709551615},
    'f64': {'type': 'number'},
}


def schema_type(kind):
    if kind.startswith('Option<'):
        return {'anyOf': [schema_type(kind[7:-1]), {'type': 'null'}]}
    if kind.startswith('Vec<'):
        return {'type': 'array', 'items': schema_type(kind[4:-1])}
    return dict(PRIMITIVES[kind]) if kind in PRIMITIVES else {'$ref': '#/$defs/' + kind}


def existing_definitions():
    legacy = json.loads((ROOT / 'schema/media-v1.schema.json').read_text(encoding='utf-8'))['$defs']
    selected = {}

    def collect(name):
        if name in selected:
            return
        selected[name] = copy.deepcopy(legacy[name])
        for reference in re.findall(r'"\$ref":\s*"#\/\$defs\/([^\"]+)"', json.dumps(selected[name])):
            collect(reference)
    collect('MediaTarget')
    collect('StreamOptions')
    return selected


def generate():
    definitions = existing_definitions()
    definitions.update({
        'StreamSchemaVersion': {'type': 'integer', 'const': 2},
        'StreamRequestId': {'type': 'string', 'pattern': '^[0-9a-f]{32}$'},
        'StreamRevision': {'type': 'integer', 'minimum': 1, 'maximum': 18446744073709551615},
    })
    lines = [
        '// SPDX-License-Identifier: AGPL-3.0-only',
        '// 由 tools/generate_stream_models.py 生成；v1 字段表保持独立。',
        'use crate::*;', 'use serde::{Deserialize, Serialize};', '',
    ]
    for name, (kind, fields) in MODELS.items():
        if kind == 'enum':
            lines += ['#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]',
                      '#[serde(rename_all = "snake_case")]', f'pub enum {name} {{']
            lines += ['    ' + field + ',' for field in fields]
            definitions[name] = {'type': 'string', 'enum': [snake(field) for field in fields]}
        else:
            lines += ['#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]',
                      '#[serde(deny_unknown_fields)]', f'pub struct {name} {{']
            properties = {}
            for field, spec in fields.items():
                rust_type, constraints = parts(spec)
                if rust_type.startswith('Option<'):
                    lines.append('    #[serde(deserialize_with = "crate::validation::required_option")]')
                lines.append(f'    pub {field}: {rust_type},')
                properties[field] = dict(schema_type(rust_type), **constraints)
            definitions[name] = {'type': 'object', 'additionalProperties': False,
                                 'required': list(fields), 'properties': properties}
        lines += ['}', '']
    definitions['StreamContractDocument'] = {
        'type': 'object', 'additionalProperties': False,
        'required': ['schema_version', 'type', 'value'],
        'properties': {'schema_version': {'$ref': '#/$defs/StreamSchemaVersion'},
                       'type': {'enum': list(MODELS)}, 'value': {}},
        'allOf': [{'if': {'properties': {'type': {'const': name}}},
                   'then': {'properties': {'value': {'$ref': '#/$defs/' + name}}}}
                  for name in MODELS],
    }
    schema = {'$schema': 'https://json-schema.org/draft/2020-12/schema',
              '$id': 'urn:oreach:media:stream:v2', 'title': 'Oreach independent stream change v2',
              '$ref': '#/$defs/StreamContractDocument', '$defs': definitions}
    return {ROOT / 'src/stream_v2.rs': '\n'.join(lines),
            ROOT / 'schema/stream-v2.schema.json': json.dumps(schema, ensure_ascii=False, indent=2) + '\n'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    stale = []
    for path, text in generate().items():
        content = text.encode('utf-8')
        if args.check:
            if not path.is_file() or path.read_bytes() != content:
                stale.append(str(path))
        else:
            path.write_bytes(content)
    if stale:
        raise SystemExit('v2生成物漂移：\n' + '\n'.join(stale))
    print('v2类型与Schema一致' if args.check else '已生成独立v2类型与Schema')


if __name__ == '__main__':
    main()
