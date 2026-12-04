# SPDX-License-Identifier: AGPL-3.0-only
"""仅云端：真实Sunshine配对一次、新句柄双重启、缓存撤销/换证和HTTPS取消。"""
import argparse
import copy
import ctypes as C
import json
import os
from pathlib import Path
import time
from concurrent.futures import ThreadPoolExecutor
from native_client import Client, Error, I32, U64, NativeError, configuration
from sunshine_harness import Sunshine, StalledRtsp, expected, pair
from cached_restart_evidence import bindings, verify_native
from client_stream_exports import require_hosted


class PrivateSunshine(Sunshine):
    def start(self):
        previous = os.environ.get('OREACH_PRIVATE_STATE_DIR')
        os.environ['OREACH_PRIVATE_STATE_DIR'] = str(self.directory.resolve())
        try:
            super().start()
        finally:
            if previous is None:
                os.environ.pop('OREACH_PRIVATE_STATE_DIR', None)
            else:
                os.environ['OREACH_PRIVATE_STATE_DIR'] = previous


class CachedClient(Client):
    def __init__(self, library, store):
        super().__init__(library, store)
        try:
            function = self.lib.oreach_media_client_revalidate_pairing_v2
            function.argtypes, function.restype = [U64, C.POINTER(Error)], I32
            self.functions['revalidate'] = function
        except BaseException:
            self.close()
            raise

    def revalidate(self):
        return self.call('revalidate', self.handle)

    def select_launch(self, previous=None):
        apps = [app for app in self.list_apps() if app['app_name'] == 'Desktop']
        assert len(apps) == 1, '真实应用列表必须唯一匹配'
        app = apps[0]
        if previous is not None:
            assert app == previous, '缓存重启不能切换真实应用ID'
        request = {'schema_version': 1, 'app': app, 'resume': False}
        resumed = False
        try:
            self.json_call('launch', request)
        except NativeError as error:
            if error.code != -4:
                raise
            request['resume'] = True
            self.json_call('launch', request)
            resumed = True
        return app, resumed


def run(args):
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    host = None
    store = {'gamestream/v1/local/client_unique_id': b'a183fae159bd0123'}
    client = None
    evidence = {'kind': 'real-native-cached-restart', 'source_sha': args.source_sha,
                'checks': {}, 'streams': [], 'pin_submissions': 0, 'status': 'failed'}
    try:
        evidence.update(bindings(args.library, args.sunshine))
        if args.source_sha != evidence['source_sha']:
            raise ValueError('测试候选 SHA 与真正 runner 事件不一致')
        host = PrivateSunshine(args.sunshine.resolve(), output / 'private-host', args.base)
        host.start()
        config = configuration(args.base, host.fingerprint())
        config['options']['bitrate_kbps'] = 8000
        selected = None
        handles = []
        for index, bitrate in enumerate([8000, 14000, 8000]):
            client = CachedClient(args.library.resolve(), store)
            handles.append(client.handle)
            current = copy.deepcopy(config)
            current['options']['bitrate_kbps'] = bitrate
            client.configure(current)
            if index == 0:
                pair(client, host, attempt='initial-cached-restart')
                evidence['pin_submissions'] += 1
            else:
                before = copy.deepcopy(store)
                client.revalidate()
                assert store == before, '已有身份核验不能修改安全存储'
            selected, resumed = client.select_launch(selected)
            client.call('start', client.handle)
            assert client.frame_ready.wait(10), '新native未收到真实H264访问单元'
            assert not host.prompt.is_set(), '缓存重启产生第二次PIN提示'
            handle = client.handle
            client.close()
            evidence['streams'].append({'revision': index + 1, 'native_handle': handle,
                                        'requested_bitrate_kbps': bitrate, 'resume': resumed,
                                        'received_access_units': len(client.video_frames),
                                        'first_access_unit': client.video_frames[0],
                                        'context': current['context'], 'endpoint': current['endpoint']})
        assert len(set(handles)) == 3
        assert evidence['pin_submissions'] == 1
        evidence['checks']['one_pair_two_new_native_restarts'] = True
        prefix = 'gamestream/v1/test-peer/'
        keys = ['gamestream/v1/local/client_unique_id'] + [prefix + name for name in
                ('client_unique_id', 'client_certificate_pem', 'client_private_key_pem', 'server_certificate_der')]
        for key in keys:
            missing = copy.deepcopy(store)
            missing.pop(key)
            before = copy.deepcopy(missing)
            client = CachedClient(args.library.resolve(), missing)
            try:
                client.configure(config)
                expected(-16, client.revalidate)
                assert missing == before, '缺缓存不能生成或补写身份'
                assert not host.prompt.is_set()
            finally:
                client.close()
        evidence['checks']['all_five_missing_cache_entries_fail_without_writes'] = True
        changed = copy.deepcopy(config)
        changed['offer']['server_certificate_sha256'] = '00' * 32
        client = CachedClient(args.library.resolve(), store)
        try:
            client.configure(changed)
            evidence['checks']['changed_offer'] = expected(-19, client.revalidate)
        finally:
            client.close()
        # 真实host移除配对状态但保留证书；HTTPS身份仍可信，paired必须失败。
        host.stop()
        state = host.directory / 'state.json'
        assert state.is_file(), '实际配对未持久化host状态'
        state.rename(host.directory / 'state-paired.previous.json')
        host.start()
        assert host.fingerprint() == config['offer']['server_certificate_sha256']
        before = copy.deepcopy(store)
        client = CachedClient(args.library.resolve(), store)
        try:
            client.configure(config)
            evidence['checks']['host_revoked_cached_pair'] = expected(-16, client.revalidate)
            assert store == before and not host.prompt.is_set()
        finally:
            client.close()
        # 真实TLS服务端换证，旧offer和固定DER必须拒绝，不能转成HTTP配对。
        host.stop()
        host.cert.rename(host.directory / 'host.previous.pem')
        host.key.rename(host.directory / 'host-key.previous.pem')
        host.start()
        assert host.fingerprint() != config['offer']['server_certificate_sha256']
        client = CachedClient(args.library.resolve(), store)
        try:
            client.configure(config)
            evidence['checks']['changed_tls_certificate'] = expected(-19, client.revalidate)
            assert store == before
        finally:
            client.close()
        host.stop()
        # 接收真实TLS连接但不完成握手，用interrupt验证正在进行的HTTPS核验可取消。
        stall = StalledRtsp(args.base - 5)
        try:
            client = CachedClient(args.library.resolve(), store)
            client.configure(config)
            with ThreadPoolExecutor(max_workers=1) as pool:
                pending = pool.submit(client.revalidate)
                until = time.monotonic() + 3
                while not stall.connections and time.monotonic() < until:
                    time.sleep(.01)
                assert stall.connections, '缓存核验没有建立实际HTTPS连接'
                client.call('interrupt', client.handle)
                evidence['checks']['cancel_in_https_serverinfo'] = expected(-22, lambda: pending.result(timeout=3))
            assert store == before
        finally:
            try:
                stall.close()
            finally:
                if client is not None and client.handle:
                    client.close()
        evidence['status'] = 'passed'
    except BaseException as error:
        evidence['error'] = str(error)
        raise
    finally:
        try:
            try:
                if client is not None and client.handle:
                    client.close()
            finally:
                if host is not None:
                    host.stop()
            evidence['cleanup'] = {
                'client_closed': client is None or not client.handle,
                'host_exited': host is not None and host.process is not None and host.process.poll() is not None,
                'host_reader_joined': host is not None and host.reader is not None and not host.reader.is_alive(),
            }
            if evidence['status'] == 'passed':
                verify_native(evidence, bindings(args.library, args.sunshine))
        except BaseException as error:
            evidence.update(status='failed', cleanup_error=str(error))
            raise
        finally:
            # private-host保存测试身份，CI只归档此不含密钥的结果文件。
            (output / 'evidence.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    return evidence


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--library', type=Path, required=True)
    parser.add_argument('--sunshine', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--source-sha', required=True)
    parser.add_argument('--base', type=int, default=47989)
    args = parser.parse_args()
    require_hosted()
    if len(args.source_sha) != 40 or any(c not in '0123456789abcdef' for c in args.source_sha):
        parser.error('必须提供候选完整Git SHA')
    run(args)
