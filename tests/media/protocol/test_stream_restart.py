# SPDX-License-Identifier: AGPL-3.0-only
"""本机可运行：源码约束与内存时序模型，结果不代表Rust/native/媒体通过。"""
from dataclasses import dataclass, field
import hashlib
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[3]
CLIENT = ROOT / 'engine/media-client'


class Rejected(Exception):
    pass


@dataclass
class Approval:
    lease: object = field(default_factory=object)
    route: object = field(default_factory=object)
    surface: int = 5
    context: tuple = ('session', 2, 9, 7)
    live: bool = True


class LifecycleModel:
    """模拟已绑定的资源与阶段边界；不模拟TLS或实际线程调度。"""
    def __init__(self, supported=True):
        self.approval = Approval()
        self.supported = supported
        self.slot = None
        self.saved = None
        self.next_handle = 1
        self.pairs = 0
        self.trace = []
        self.cache = {'id': 'original', 'cert': 'client', 'key': 'private', 'pin': 'server'}

    def stop(self, join=True):
        if self.slot is not None:
            self.trace.extend(['interrupt', 'wait_start', 'stop'])
            if not join:
                raise Rejected('join_pending')
            self.trace.extend(['sink_close', 'destroy'])
            self.slot = None

    def start(self, revision=1, request_id=None, approval=None, cancel=None, fail=None):
        restarting = revision != 1 or request_id is not None
        if restarting and not self.supported:
            raise Rejected('unsupported')
        if self.slot is not None:
            raise Rejected('busy')
        approval = approval or self.approval
        if not approval.live:
            raise Rejected('revoked')
        if restarting:
            if self.saved is None:
                raise Rejected('no_previous_success')
            old_revision, seen = self.saved
            if approval is not self.approval or revision <= old_revision or not request_id or request_id in seen:
                raise Rejected('stale')
            seen = seen | {request_id}
        else:
            seen = set()
        self.saved = None
        self.slot = self.next_handle
        self.next_handle += 1
        stages = ['create', 'sink', 'configure', 'revalidate' if restarting else 'pair', 'list', 'launch', 'start']
        try:
            for stage in stages:
                self.trace.append(stage)
                if stage == 'pair':
                    if self.pairs:
                        raise Rejected('manager_attempt_busy')
                    self.pairs += 1
                if stage == 'revalidate' and len(self.cache) != 4:
                    raise Rejected('missing_cache')
                if stage in (cancel, fail):
                    raise Rejected(stage)
            self.saved = (revision, seen)
        except Rejected:
            self.stop()
            raise


class SourceContract(unittest.TestCase):
    def text(self, name):
        return (CLIENT / name).read_text(encoding='utf-8')

    def test_fixed_c0_signature_and_same_owner(self):
        contract = (ROOT / 'engine/media-api/src/stream_backend.rs').read_text(encoding='utf-8')
        source = self.text('src/stream_restart.rs')
        self.assertIn('key: StreamKey,', contract)
        self.assertIn('operation: OperationContext,', contract)
        self.assertIn('impl ClientStreamControl for MoonlightClient', source)
        self.assertIn('self.start_session(request, operation, Some(key))', source)
        self.assertIn('request.options.packet_size + STREAM_DATAGRAM_HEADER_BYTES as u32', source)
        session = self.text('src/session.rs')
        self.assertIn('self.start_session(request, operation, None)', session)
        self.assertIn('if slot.active.is_some()', session)
        self.assertLess(session.index('if slot.active.is_some()'), session.index('state.validate(&request, &key, &operation)'))

    def test_restart_has_no_pair_prepare_or_identity_creation(self):
        session = self.text('src/session.rs')
        cached = session.split('if restart.is_some() {', 1)[1].split('} else {', 1)[0]
        self.assertIn('client.revalidate_pairing()', cached)
        self.assertNotIn('pairing::', cached)
        identity = session.split('let identity = if let Some(state) = &restart {', 1)[1].split('} else {', 1)[0]
        self.assertIn('state.identity.clone()', identity)
        self.assertNotIn('unique_id(', identity)
        self.assertLess(session.index('pairing::arm('), session.index('client.authenticate('))
        self.assertIn('let apps = blocking(s.clone(), |client| client.list()).await?', session)
        self.assertIn('state.validate_app(&app)?', session)
        self.assertIn('launch_session.validate()?;', session)

    def test_private_optional_symbol_preserves_v1_and_sink(self):
        ffi = self.text('src/ffi.rs')
        self.assertIn('revalidate_pairing: Option<Simple>', ffi)
        optional = ffi.split('revalidate_pairing: library', 1)[1].split('launch:', 1)[0]
        self.assertIn('.ok()', optional)
        self.assertNotIn('symbol(&library', optional)
        native = self.text('native/client_bridge.c')
        header = self.text('native/client_stream_control.h')
        name = 'oreach_media_client_revalidate_pairing_v2'
        self.assertIn(name, header)
        body = native.split(name, 1)[1].split('oreach_media_client_list_apps_v1', 1)[0]
        self.assertIn('om::ensure_server(*c,true)', body)
        self.assertIn('!c->initialized&&!c->launched', body)
        self.assertIn('c->server.paired&&c->paired', body)
        self.assertNotIn('gs_pair', body)
        frozen = ROOT / 'engine/native/include/oreach_media_v1.h'
        self.assertEqual(hashlib.sha256(frozen.read_bytes()).hexdigest(), '9c8756f1ac35ad92ec86fe9a4f8ddbd4b61fecc7c774e5ab150ff4ed33e30885')
        self.assertNotIn(name, frozen.read_text())

    def test_cached_path_requires_complete_pinned_identity_and_https(self):
        native = self.text('native/client_bridge.c')
        cached = native.split('static void cached_identity(', 1)[1].split('static void ensure_server(', 1)[0]
        for name in ['gamestream/v1/local/client_unique_id', 'client_unique_id', 'client_certificate_pem', 'client_private_key_pem', 'server_certificate_der']:
            self.assertIn(name, cached)
        self.assertIn('fingerprint==c.fingerprint', cached)
        self.assertNotIn('write_secret', cached)
        self.assertNotIn('init_identity', cached)
        self.assertIn('if(cached) cached_identity(c); else init_identity(c);', native)
        patch = (ROOT / 'third_party/media/patches/moonlight/0001-embedded-identity-pinning.patch').read_text(encoding='utf-8')
        self.assertIn('+  ret = load_serverinfo(server, oreach_gs_has_pin());', patch)
        http = self.text('native/gamestream_http.c')
        self.assertIn('CRYPTO_memcmp(pin.data(),der,n)==0', http)
        self.assertIn('CURLOPT_SSL_VERIFYPEER,1L', http)

    def test_restart_is_bound_to_existing_resources_and_new_operation(self):
        source = self.text('src/stream_restart.rs')
        for token in ['Weak::ptr_eq(&self.lease', 'Weak::ptr_eq(&self.route', 'request.surface_id != self.surface', 'key.context != request.context', 'request.offer != self.offer', 'key.revision <= self.revision', 'self.requests.contains(id)', 'self.operation == operation.operation_id', 'Weak::ptr_eq(&self.cancellation', 'Weak::ptr_eq(&self.events']:
            self.assertIn(token, source)
        for token in ['from_authenticated(', 'RouteLease::new(', 'take_route(', '.cancel()', 'authorize(']:
            self.assertNotIn(token, source)

    def test_cleanup_and_final_validation_order(self):
        source = self.text('src/session.rs')
        cleanup = source.split('async fn cleanup(', 1)[1].split('async fn run(', 1)[0]
        tokens = ['s.interrupt()', 'client.library.stop', 'owner.close()', 'client.destroy()', 'slot.active.take()']
        positions = [cleanup.index(token) for token in tokens]
        self.assertEqual(positions, sorted(positions))
        stop = source.split('fn stop(&self, context:', 1)[1]
        self.assertLess(stop.index('s.wait_start().await'), stop.index('cleanup(inner, s).await'))
        self.assertIn('let value = f(native)?;\n        s.validate()?;', source)
        finish = source.split('// 只有真实 native.start', 1)[1].split('impl MoonlightClient', 1)[0]
        self.assertLess(finish.index('s.validate()?'), finish.index('slot.restart = Some('))
        self.assertNotIn('route.cancel()', source)

    def test_cloud_tests_registered_and_no_optional_skips(self):
        cargo = self.text('Cargo.toml')
        self.assertIn('name = "stream_restart"', cargo)
        self.assertIn('path = "../../tests/media/protocol/cached_restart.rs"', cargo)
        rust = (ROOT / 'tests/media/protocol/cached_restart.rs').read_text(encoding='utf-8')
        self.assertEqual(rust.count('#[test]'), 12)
        self.assertNotIn('#[ignore]', rust)
        real = (ROOT / 'tests/media/protocol/cached_restart_native.py').read_text(encoding='utf-8')
        self.assertIn("expected(-16, client.revalidate)", real)
        self.assertIn("expected(-19, client.revalidate)", real)
        self.assertIn("expected(-22, lambda: pending.result(timeout=3))", real)


class TimingModel(unittest.TestCase):
    def initial(self):
        model = LifecycleModel()
        model.start()
        model.stop()
        return model

    def test_two_restarts_use_new_handles_without_pairing(self):
        model = self.initial()
        for revision in [2, 3]:
            model.start(revision, str(revision))
            self.assertEqual(model.slot, revision)
            model.stop()
        self.assertEqual(model.pairs, 1)
        self.assertEqual(model.trace.count('revalidate'), 2)
        self.assertTrue(model.approval.live)

    def test_old_slot_and_unfinished_join_reject_new_handle(self):
        model = LifecycleModel()
        model.start()
        with self.assertRaises(Rejected):
            model.stop(join=False)
        with self.assertRaisesRegex(Rejected, 'busy'):
            model.start(2, 'two')
        self.assertEqual(model.next_handle, 2)
        model.stop()
        model.start(2, 'two')

    def test_missing_support_preserves_running_v1(self):
        model = LifecycleModel(supported=False)
        model.start()
        before = list(model.trace)
        with self.assertRaisesRegex(Rejected, 'unsupported'):
            model.start(2, 'two')
        self.assertEqual(model.trace, before)
        self.assertEqual(model.slot, 1)

    def test_cross_approval_old_revision_and_duplicate_key(self):
        model = self.initial()
        for revision, request, approval in [(2, 'two', Approval()), (1, 'old', None), (2, None, None)]:
            with self.assertRaises(Rejected):
                model.start(revision, request, approval)
        # 校验拒绝不消费原关联，后续有效的新请求仍可重启。
        model.start(2, 'two')
        model.stop()
        with self.assertRaisesRegex(Rejected, 'stale'):
            model.start(3, 'two')

    def test_cancel_and_failure_every_restart_boundary_reclaims_slot(self):
        for stage in ['create', 'sink', 'configure', 'revalidate', 'list', 'launch', 'start']:
            for mode in ['cancel', 'fail']:
                with self.subTest(stage=stage, mode=mode):
                    model = self.initial()
                    with self.assertRaises(Rejected):
                        model.start(2, 'two', **{mode: stage})
                    self.assertIsNone(model.slot)
                    self.assertIsNone(model.saved)
                    self.assertEqual(model.trace[-5:], ['interrupt', 'wait_start', 'stop', 'sink_close', 'destroy'])
                    self.assertEqual(model.pairs, 1)

    def test_revocation_and_missing_cache_never_create_new_identity(self):
        model = self.initial()
        model.approval.live = False
        with self.assertRaisesRegex(Rejected, 'revoked'):
            model.start(2, 'two')
        self.assertEqual(model.next_handle, 2)
        for entry in ['id', 'cert', 'key', 'pin']:
            model = self.initial()
            model.cache.pop(entry)
            before = model.cache.copy()
            with self.assertRaisesRegex(Rejected, 'missing_cache'):
                model.start(2, 'two')
            self.assertEqual(model.cache, before)
            self.assertEqual(model.pairs, 1)
            self.assertIsNone(model.slot)


if __name__ == '__main__':
    unittest.main(verbosity=2)
