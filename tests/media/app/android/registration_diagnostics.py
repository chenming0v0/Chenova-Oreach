#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""只读解析已收集的 host/client-files.tar；白名单摘要不改变系统测试结论。"""
import argparse
import json
from pathlib import Path
import tarfile

MEMBER = 'files/media-evidence/app/registration.json'
STAGES = {
    'open_started', 'login_requested', 'login_validated', 'store_written',
    'activity_launch_requested', 'activity_resumed', 'registration_wait_started', 'registration_observed',
}
OUTCOMES = {'pending', 'registered', 'timeout', 'error'}
CODES = {
    'unauthorized', 'invalid_credentials', 'invalid_input', 'invalid_response', 'invalid_state',
    'identity_changed', 'device_configuration', 'source_mismatch', 'official_not_configured',
    'permission_denied', 'certificate', 'fingerprint', 'rate_limited', 'timeout', 'unavailable',
    'unsupported', 'cancelled', 'busy', 'io', 'internal', 'not_found', 'unknown',
}
KINDS = {'engine', 'json', 'cancelled', 'io', 'other', 'wait'}


def _scalars(value, booleans=(), numbers=()):
    if not isinstance(value, dict):
        return {}
    result = {key: value[key] for key in booleans if type(value.get(key)) is bool}
    result.update({key: value[key] for key in numbers if type(value.get(key)) is int})
    return result


def _code(value):
    return value if isinstance(value, str) and value in CODES else 'unknown'


def _failure(value):
    result = _scalars(value, numbers=('elapsed_ms',))
    kind = value.get('kind')
    result['kind'] = kind if isinstance(kind, str) and kind in KINDS else 'other'
    result['code'] = _code(value.get('code'))
    return result


def summarize_document(document):
    if not isinstance(document, dict) or type(document.get('schema_version')) is not int or document['schema_version'] != 1:
        return {'read_status': 'invalid_schema'}
    attempts = document.get('attempts')
    if not isinstance(attempts, list) or not attempts:
        return {'read_status': 'invalid_schema'}
    output = []
    for value in attempts:
        if not isinstance(value, dict) or type(value.get('attempt')) is not int or value['attempt'] < 1:
            return {'read_status': 'invalid_schema'}
        if not isinstance(value.get('outcome'), str) or value['outcome'] not in OUTCOMES:
            return {'read_status': 'invalid_schema'}
        if not isinstance(value.get('last_stage'), str) or value['last_stage'] not in STAGES:
            return {'read_status': 'invalid_schema'}
        stages = value.get('stages')
        if not isinstance(stages, list) or any(not isinstance(stage, dict) or not isinstance(stage.get('stage'), str) or stage['stage'] not in STAGES for stage in stages):
            return {'read_status': 'invalid_schema'}
        item = _scalars(value, numbers=('attempt', 'started_at_epoch_ms', 'elapsed_ms', 'poll_count', 'poll_error_count'))
        item.update(outcome=value['outcome'], last_stage=value['last_stage'])
        item['stages'] = [dict(_scalars(stage, numbers=('elapsed_ms',)), stage=stage['stage']) for stage in stages]
        if isinstance(value.get('storage'), dict):
            item['storage'] = _scalars(value['storage'], booleans=(
                'profile_matches', 'selected_matches', 'token_matches', 'expiry_matches',
                'login_time_present', 'registration_paused',
            ))
        if isinstance(value.get('last_status'), dict):
            status = value['last_status']
            item['last_status'] = _scalars(status, booleans=('registered', 'profile_matches', 'lease_present'),
                numbers=('elapsed_ms', 'expires_at', 'listening_until', 'polling_until'))
            item['last_status']['status_error_code'] = None if status.get('status_error_code') is None else _code(status['status_error_code'])
        if isinstance(value.get('last_poll'), dict):
            poll = value['last_poll']
            item['last_poll'] = _scalars(poll, numbers=('elapsed_ms',))
            item['last_poll']['result'] = poll.get('result') if poll.get('result') in ('response', 'error') else 'unknown'
        if isinstance(value.get('account_ui'), dict):
            account = value['account_ui']
            item['account_ui'] = _scalars(account, booleans=(
                'token_pending_visible', 'backend_unavailable_visible', 'busy_visible',
                'registered_device_visible', 'verification_action_visible',
            ), numbers=('elapsed_ms',))
            codes = account.get('notice_codes')
            if isinstance(codes, list):
                item['account_ui']['notice_codes'] = sorted({_code(code) for code in codes})
        for key in ('last_error', 'storage_error', 'account_ui_error', 'failure'):
            if isinstance(value.get(key), dict):
                item[key] = _failure(value[key])
        output.append(item)
    return {'read_status': 'present', 'schema_version': 1, 'attempts': output}


def summarize_archive(path):
    try:
        with tarfile.open(path, 'r:*') as archive:
            member = next((item for item in archive.getmembers() if item.isfile() and item.name.removeprefix('./') == MEMBER), None)
            if member is None:
                return {'read_status': 'missing'}
            with archive.extractfile(member) as source:
                document = json.load(source)
    except FileNotFoundError:
        return {'read_status': 'missing_archive'}
    except (json.JSONDecodeError, UnicodeError):
        return {'read_status': 'invalid_json'}
    except (OSError, tarfile.TarError):
        return {'read_status': 'invalid_archive'}
    return summarize_document(document)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path, help='已下载的 host-files.tar 或 client-files.tar')
    args = parser.parse_args()
    print(json.dumps(summarize_archive(args.archive), ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
