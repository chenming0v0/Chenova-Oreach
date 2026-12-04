# SPDX-License-Identifier: AGPL-3.0-only
"""74静态语法、接线、行尾及独占范围校验；不导入应用，不执行runner。"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import sys


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--dependency-path', type=Path, required=True)
    parser.add_argument('--baseline', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--original', type=Path, required=True)
    args = parser.parse_args()
    sys.path.insert(0, str(args.dependency_path))
    from tree_sitter import Language, Parser
    import tree_sitter_kotlin
    import tree_sitter_rust
    parsers = {'.kt': Parser(Language(tree_sitter_kotlin.language())),
               '.rs': Parser(Language(tree_sitter_rust.language()))}
    root = Path(__file__).resolve().parents[4]
    desktop = root / 'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop'
    files = list((desktop / 'media/shared').glob('*.kt'))
    files += [desktop / name for name in ['DesktopWindow.kt', 'DesktopMediaSecrets.kt',
              'media/client/DesktopInputMapper.kt', 'media/client/DesktopMediaLifecycle.kt']]
    files += list((root / 'desktopApp/src/test').rglob('*.kt'))
    files += [root / 'engine/ffi/src/assembly' / (name + '.rs') for name in
              ['api', 'authorization', 'control_plane', 'control_plane_tests', 'mod', 'windows']]
    files += [root / 'engine/ffi/tests/media_route_takeover.rs']
    files += list(Path(__file__).parent.glob('*.py'))
    files += [Path(__file__).parent / 'README.md']
    hashes = {}
    for path in files:
        data = path.read_bytes()
        assert not data.startswith(b'\xef\xbb\xbf') and b'\r' not in data, path
        text = data.decode('utf8')
        assert text.endswith('\n') and all(line == line.rstrip() for line in text.splitlines()), path
        if path.suffix in parsers:
            tree = parsers[path.suffix].parse(data)
            assert not tree.root_node.has_error, (path, str(tree.root_node)[:400])
        if path.suffix == '.py': ast.parse(text, filename=str(path))
        hashes[path.relative_to(root).as_posix()] = hashlib.sha256(data).hexdigest()
    def read(path): return (root / path).read_text(encoding='utf8')
    assembly = 'engine/ffi/src/assembly/'
    control = read(assembly + 'control_plane.rs')
    assert 'engine.authenticated_session()' in control and 'self.take_media_transport(' in control
    assert 'engine.inner.request("status", "{}")' in control and 'route.lease.validate()?' in control
    assert 'authorize(' not in control and 'create_media_invitation(' not in control
    assert control.index('job.bind_transport(&transport)') < control.index('checking.validate_transport(')
    for field in ['profile_id', 'route_id', 'session_id', 'peer_device_id', 'peer_public_key', 'role', 'generation', 'grant']:
        assert field in control
    authorization = read(assembly + 'authorization.rs')
    cancel = authorization.split('pub(super) fn cancel(')[1].split('pub(super) fn release(')[0]
    assert '.start' not in cancel and '.cleanup' not in cancel
    assert 'received_offer()' in authorization and 'MediaPhase::Closed' in authorization
    api = read(assembly + 'api.rs')
    assert 'control.validate(self)?' in api and '*started = Some(' in api
    windows = read(assembly + 'windows.rs')
    assert 'new_quic_readers' in windows and 'new_quic(' not in windows
    shared = (desktop / 'media/shared/WindowsMediaPlatformPort.kt').read_text(encoding='utf8')
    assert 'applicationScope.async' in shared and 'withContext(NonCancellable)' in shared
    assert shared.index('backend.takeover(auth)') < shared.index('surfaces.create(') < shared.index('backend.start(')
    assert 'pairingPin = null' in shared and 'acceptedTarget(accepted, auth)' in shared
    assert 'capabilities' in shared and 'value.canControl' in shared and '"release_all"' in shared
    surface = (desktop / 'media/shared/SharedMediaSurface.kt').read_text(encoding='utf8')
    assert surface.index('lifecycle.close()') < surface.index('window.dispose()')
    window = (desktop / 'DesktopWindow.kt').read_text(encoding='utf8')
    assert 'mediaPlatform = platform' in window and 'WindowsMediaContent(platform' in window
    assert '高级 · 手动媒体邀请' in window
    baseline = json.loads(args.baseline.read_text(encoding='utf8'))
    protected = [p for p in baseline if p.startswith('app/src/')]
    protected += ['engine/ffi/src/trusted.rs', 'desktopApp/build.gradle.kts',
                  'engine/ffi/src/assembly/paths.rs', 'engine/ffi/src/assembly/secrets.rs']
    for path in protected:
        assert hashlib.sha256((root / path).read_bytes()).hexdigest() == baseline[path]['sha256'], path
    # 其他任务可并行更新入口/platform；单独报告变化，不修改或覆盖。
    concurrent = {}
    for path in baseline:
        if path == 'engine/ffi/src/lib.rs' or path.startswith('engine/ffi/src/platform/') or path.endswith('Cargo.toml') or path.endswith('Cargo.lock'):
            current = hashlib.sha256((root / path).read_bytes()).hexdigest()
            if current != baseline[path]['sha256']: concurrent[path] = current
    original_windows = (args.original / assembly / 'windows.rs').read_text(encoding='utf8')
    def mtu_block(text):
        return text.split('// common-c AudioStream')[1].split('// client的唯一acceptor')[0]
    assert mtu_block(windows) == mtu_block(original_windows), 'MTU策略变化'
    # 73可并行写route.rs；记录当前hash，不将外部变更当成本轮写入。
    route = 'engine/ffi/src/assembly/route.rs'
    route_hash = hashlib.sha256((root / route).read_bytes()).hexdigest()
    result = {'status': 'static-only-passed', 'compiled': False, 'application_tests_run': False,
              'files': hashes, 'protected_unchanged': protected, 'concurrent_changes': concurrent, 'mtu_unchanged': True,
              'route_hash': route_hash, 'route_equal_initial': route_hash == baseline[route]['sha256']}
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf8')
    print(f'{len(hashes)} files parsed; {len(protected)} protected files unchanged; route_equal_initial={result["route_equal_initial"]}')


if __name__ == '__main__':
    main()
