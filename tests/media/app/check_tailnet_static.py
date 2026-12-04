#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""86纯文件、语法、行尾与可信接线检查；不加载应用、不编译、不执行媒体测试。"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import re
import sys


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dependency-path', type=Path, required=True)
    parser.add_argument('--baseline', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    sys.path.insert(0, str(args.dependency_path))
    from tree_sitter import Language, Parser
    import tree_sitter_kotlin
    import tree_sitter_rust
    parsers = {'.kt': Parser(Language(tree_sitter_kotlin.language())),
               '.rs': Parser(Language(tree_sitter_rust.language()))}
    root = Path(__file__).resolve().parents[3]
    paths = ['engine/ffi/src/trusted.rs', 'engine/ffi/tests/tailnet_route_boundary.rs']
    paths += ['engine/ffi/src/assembly/' + n + '.rs' for n in
              ['mod', 'tailnet', 'tailnet_tests', 'tailnet_cloud_tests', 'control_plane', 'authorization', 'windows']]
    paths += ['engine/ffi/src/android_assembly/' + n + '.rs' for n in
              ['mod', 'api', 'binding', 'job', 'runtime', 'route', 'lifecycle', 'secrets']]
    desktop = 'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/'
    android = 'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/'
    paths += [desktop + 'DesktopMediaSecrets.kt', desktop + 'media/shared/SharedMediaBackend.kt',
              android + 'media/MediaBindings.kt', android + 'media/MediaCoordinator.kt', android + 'media/MediaRouteMapping.kt',
              'androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media/app/TailnetRouteMappingTest.kt',
              'desktopApp/src/test/kotlin/io/github/chenming0v0/oreach/desktop/media/shared/TailnetMediaPlatformPortTest.kt',
              'tests/media/app/check_tailnet_static.py', 'tests/media/app/TAILNET86.md']
    hashes = {}
    for name in paths:
        path = root / name
        data = path.read_bytes()
        assert b'\r' not in data and not data.startswith(b'\xef\xbb\xbf'), name
        assert data.endswith(b'\n') and not re.search(rb'[ \t]+\n', data), name
        data.decode('utf-8')
        if path.suffix in parsers:
            tree = parsers[path.suffix].parse(data)
            assert not tree.root_node.has_error, (name, str(tree.root_node)[:500])
        elif path.suffix == '.py':
            ast.parse(data, filename=name)
        hashes[name] = hashlib.sha256(data).hexdigest()
    def read(name):
        return (root / name).read_text(encoding='utf-8')
    tailnet = read('engine/ffi/src/assembly/tailnet.rs')
    for code in ['engine.inner.request("tailnet_media", &payload)', 'engine.take_tailnet_media(',
                 'owner.validate()?', 'owner.role()', 'owner.snapshot()', 'Arc::ptr_eq',
                 'expected.profile_id.is_empty()', 'expected.peer_public_key.is_empty()',
                 '"current_node"', '"local_generation"', '"peer_id"']:
        assert code in tailnet, code
    claim = tailnet.split('pub fn claim(')[1].split('pub fn owner(')[0]
    assert claim.index('*self.owner.lock()') < claim.index('owner.cancel()')
    for path in ['engine/ffi/src/assembly/windows.rs', 'engine/ffi/src/android_assembly/route.rs']:
        route = read(path)
        for token in ['GameStreamProxy::new_tailnet', 'RouteKind::Tailnet', 'new_quic_readers',
                      'owner.binding()?', 'tailnet.namespace()', 'host_hooks', 'proxy.shutdown()']:
            assert token in route, (path, token)
        assert 'new_quic(' not in route and '.authorize(' not in route
    windows = read('engine/ffi/src/assembly/authorization.rs')
    android_runtime = read('engine/ffi/src/android_assembly/runtime.rs')
    assert windows.index('*slot = Some(job.clone())') < windows.index('.spawn(move ||')
    assert android_runtime.index('*slot = Some(job.clone())') < android_runtime.index('.spawn(move ||')
    for source in [windows, read('engine/ffi/src/android_assembly/lifecycle.rs')]:
        release = source.split('pub(super) fn release(')[1].split('pub(crate) fn close(')[0]
        assert release.index('MediaPhase::Closed') < release.index('.join()') < release.index('proxy.shutdown()') < release.index('job.released.store')
        assert '.tailnet.take()' not in release and '.owner.lock()' not in release
    lifecycle = read('engine/ffi/src/android_assembly/lifecycle.rs')
    authorized = lifecycle.split('pub(super) fn authorized(')[1].split('pub(super) fn interrupt(')[0]
    for code in ['validate_token', 'job.check()', 'binding.current(engine)', 'job.context']:
        assert code in authorized, code
    binding = read('engine/ffi/src/android_assembly/binding.rs')
    assert 'tailnet.check()' in binding and 'tailnet.check_lease(lease)' in binding
    coordinator = read(android + 'media/MediaCoordinator.kt')
    assert coordinator.count('bindings.authorized(requireNotNull(authorization), 0, 0)') == 2
    shared = read(desktop + 'media/shared/WindowsMediaPlatformPort.kt')
    assert shared.index('surfaces.create(') < shared.index('backend.start(')
    surface = read(android + 'media/AndroidMediaContent.kt')
    assert 'authorization' in surface
    baseline = json.loads(args.baseline.read_text(encoding='utf-8'))
    protected = [p for p in baseline if p.startswith(('engine/core/', 'engine/media-transport/',
                 'engine/host/', 'engine/client/')) or p in
                 ['contracts/media-v1.md', 'engine/native/include/oreach_media_v1.h', 'engine/ffi/src/lib.rs']]
    protected_changes = [p for p in protected if hashlib.sha256((root / p).read_bytes()).hexdigest() != baseline[p]['sha256']]
    # 共享UI、manifest和锁可被并行owner更新，记录观察结果供主集成方区分。
    concurrent = [p for p in baseline if (p.startswith('app/src/') or p.endswith(('Cargo.toml', 'Cargo.lock')))
                  and hashlib.sha256((root / p).read_bytes()).hexdigest() != baseline[p]['sha256']]
    result = {'status': 'static-only-passed', 'compiled': False, 'application_tests_run': False,
              'media_run': False, 'files': hashes, 'protected_changes': protected_changes,
              'concurrent_changes': concurrent,
              'rust_tests_authored': 7, 'kotlin_tests_authored': 3, 'cloud_ignored_tests': 2}
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({k: v for k, v in result.items() if k != 'files'}, ensure_ascii=False))


if __name__ == '__main__':
    main()
