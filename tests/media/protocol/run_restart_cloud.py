# SPDX-License-Identifier: AGPL-3.0-only
"""真正 hosted Windows：新旧 mock ABI、同 SHA 生产 DLL 和 Rust 精确方法门禁。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
from client_stream_exports import ROOT, check_library, require_hosted
from restart_test_log import test_summary

sys.path.insert(0, str(ROOT / 'tests/media/transport'))
from cloud_evidence import checksums, file_size
sys.path.insert(0, str(ROOT / 'scripts/media'))
from prepare_interactive import verify

RESTART_TESTS = {
    'initial_pair_then_two_cached_restarts_keep_approval_route_surface_and_identity',
    'missing_optional_symbol_keeps_original_start_and_rejects_restart_before_drain',
    'restart_waits_for_old_slot_join_and_destroy',
    'restart_rejects_unrelated_resources_keys_and_reused_operation',
    'missing_or_changed_cache_fails_without_second_pin_or_identity_rewrite',
    'failure_at_each_native_restart_stage_reclaims_every_owner',
    'cancellation_at_each_native_restart_stage_waits_for_cleanup',
    'revoked_lease_route_or_surface_cannot_be_restored_by_a_new_request',
    'failed_native_or_sink_join_keeps_slot_busy_until_stop_retry_succeeds',
    'changed_actual_app_and_terminal_success_never_create_a_restartable_stream',
    'abandoned_restart_future_is_still_joined_by_stop',
    'restart_checks_v2_datagram_overhead_before_allocating_native',
}


def run(args):
    require_hosted()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    result = {'status': 'failed', 'kind': 'rust-client-lifecycle-with-test-dlls',
              'source_sha': os.environ['GITHUB_SHA'], 'run_id': os.environ['GITHUB_RUN_ID'],
              'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'], 'checks': []}
    try:
        checkout = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
        if checkout != result['source_sha']:
            raise ValueError('Rust 与生产包必须使用同一完整 SHA')
        bundle = args.bundle.resolve()
        verify(bundle)
        runtime = bundle / 'native'
        fixtures = args.fixtures.resolve()
        result['sources'] = {name: file_size(ROOT / name) for name in (
            'engine/Cargo.lock', 'engine/media-client/Cargo.toml',
            'engine/media-client/src/session.rs', 'engine/media-client/src/stream_restart.rs',
            'engine/media-client/src/ffi.rs', 'tests/media/protocol/CMakeLists.txt',
            'tests/media/protocol/cached_restart.rs', 'tests/media/protocol/cached_restart_support.rs',
            'tests/media/protocol/cached_restart_mock.cpp', 'tests/media/protocol/run_restart_cloud.py',
            'tests/media/protocol/client_stream_exports.py', 'tests/media/protocol/restart_test_log.py')}
        libraries = {'OREACH_PROTOCOL_LIBRARY': runtime / 'oreach_media_client.dll',
                     'OREACH_WINDOWS_MEDIA_LIBRARY': runtime / 'oreach_windows_media.dll',
                     'OREACH_RESTART_MOCK_LIBRARY': fixtures / 'oreach_restart_mock.dll',
                     'OREACH_RESTART_LEGACY_LIBRARY': fixtures / 'oreach_restart_legacy.dll'}
        result['libraries'] = {name: {'path': str(path), 'size': file_size(path)} for name, path in libraries.items()}
        # Python 的安全 DLL 搜索目录和 Rust 子进程的 PATH 使用同一套固定依赖。
        with os.add_dll_directory(str(runtime)):
            result['exports'] = {name: check_library(libraries[name], legacy='LEGACY' in name)
                                 for name in ('OREACH_PROTOCOL_LIBRARY', 'OREACH_RESTART_MOCK_LIBRARY',
                                              'OREACH_RESTART_LEGACY_LIBRARY')}
        env = dict(os.environ, **{name: str(path) for name, path in libraries.items()})
        env.update(PATH=str(runtime) + os.pathsep + env['PATH'], CARGO_TERM_COLOR='never', RUST_BACKTRACE='1')
        cargo = ['cargo', '+1.100.1', 'test', '--manifest-path', str(ROOT / 'engine/Cargo.toml'),
                 '--locked', '--target', 'x86_64-pc-windows-msvc']
        for label, package, target, required in (
                ('native-client', 'oreach-media-client', 'native_loading',
                 {'load_ucrt64_library_from_rust_and_call_frozen_abi'}),
                ('native-windows', 'oreach-windows-media', 'native_loading', {'msvc_loads_ucrt64_windows_sinks'}),
                ('stream-restart', 'oreach-media-client', 'stream_restart', RESTART_TESTS)):
            command = cargo + ['-p', package, '--test', target, '--', '--test-threads=1']
            record = {'name': label, 'command': command, 'exit_code': None}
            result['checks'].append(record)
            log = output / (label + '.log')
            with log.open('w', encoding='utf-8') as stream:
                process = subprocess.run(command, cwd=ROOT, env=env, stdout=stream,
                                         stderr=subprocess.STDOUT, timeout=1200)
            record['exit_code'] = process.returncode
            if process.returncode:
                raise RuntimeError(label + '实际 Rust 测试失败')
            record['tests'] = test_summary(log, required)
        result['status'] = 'passed'
    except Exception as error:
        result['error'] = str(error)
        raise
    finally:
        (output / 'results.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        checksums(output)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('bundle', 'fixtures', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    run(parser.parse_args())
