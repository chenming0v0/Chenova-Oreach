# SPDX-License-Identifier: AGPL-3.0-only
"""65纯文件合同检查：不导入应用、不启动网络、不编译Rust。"""
import ast
import hashlib
import json
import re
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SRC = ROOT / 'engine/core/src'
FILES = list(SRC.rglob('*.rs')) + list((ROOT / 'engine/core/tests').rglob('*.rs'))
FILES += [ROOT / name for name in ('engine/core/Cargo.toml', 'engine/ffi/Cargo.toml',
    'engine/ffi/src/trusted.rs', 'engine/ffi/tests/media_registry.rs', 'engine/ci/control_plane_e2e.py')]
FILES += [p for p in Path(__file__).parent.iterdir() if p.is_file()]
for path in FILES:
    raw = path.read_bytes()
    assert b'\r' not in raw and not raw.startswith(b'\xef\xbb\xbf'), path
    text = raw.decode('utf-8')
    assert text.endswith('\n'), path
    if path.suffix != '.patch':
        assert all(line.rstrip() == line for line in text.splitlines()), path
    if path.suffix == '.py':
        ast.parse(text, str(path))
    if path.suffix == '.toml':
        tomllib.loads(text)

def read(name):
    return (SRC / name).read_text(encoding='utf-8')

coordination = read('coordination.rs')
assert 'connect_candidates_with_grant_cancellable(' in coordination
assert '"granted_features":[self.grant.as_str()]' in coordination
assert '        approved.grant,' in coordination
signaling = read('control_plane/signaling.rs')
assert '"requested_grant":grant' in signaling
assert '"expected_grant":grant' in signaling
for field in ('session_id', 'pending_revision', 'accepted_revision', 'peer_key', 'grant', 'consumed'):
    assert field in read('control_plane/grant.rs'), field
assert '.consume(&value, s.expected_key, s.grant)' in read('control_plane/transport.rs')
assert 'session.grant() != s.grant.transport()' in read('control_plane/transport.rs')
assert 'accepted_expiry' in read('control_plane/transport.rs')
assert 'r.grant != grant' in read('routes.rs')
assert 'Some(self.media_manager()?)' in read('devices.rs')
assert 'from_control_plane' in read('media_connection.rs')
assert 'user_confirmed' not in read('media_connection.rs')
established = read('control_plane/established.rs')
media, diagnostic = established.split('SessionGrant::DiagnosticEcho =>', 1)
assert 'media_connection::install' in media and 'serve_diagnostic(' not in media
assert 'serve_diagnostic(' in diagnostic
assert 'manager.revoke_session(reference.session_id())' in media
assert 'native_cancel.cancel()' in media
assert '"media_ready"] = json!(false)' in media
assert '.recv(' not in established
assert 'r.validate().is_err()' in read('media_manager/authorization.rs')
assert 'self.auth.guard.cancel()' in read('media_manager/operations.rs')
assert 'close_idle' in read('media_manager/retirement.rs')
trusted = (ROOT / 'engine/ffi/src/trusted.rs').read_text()
for method in ('take_media_transport', 'media_manager', 'authenticated_session', 'tailscale_peer'):
    assert 'pub fn ' + method in trusted
cloud = (ROOT / 'engine/ci/control_plane_e2e.py').read_text()
assert '"control_plane_e2e"' in cloud and '"control_plane_media"' in cloud
assert 'github-hosted' in cloud
cases = (ROOT / 'engine/core/tests/control_plane_media.rs').read_text()
assert cases.count('#[test]') == cases.count('#[ignore') == 4
for term in ('media_grant_offer', 'media_rejection', 'media_profile_logout', 'media_authorization_expires'):
    assert term in cases
import yaml
contract_path = ROOT.parent / 'openapi.yaml'
if not contract_path.is_file():
    contract_path = ROOT.parent / 'Chenova-Onexus/openapi.yaml'
contract = yaml.safe_load(contract_path.read_text(encoding='utf-8'))
schemas = contract['components']['schemas']
assert schemas['SessionGrant']['enum'] == ['diagnostic_echo', 'media_session']
assert 'expected_grant' in schemas['SessionAcceptRequest']['properties']
assert schemas['SessionAcceptRequest']['properties']['expected_grant']['default'] == 'diagnostic_echo'
print(json.dumps({'result': 'static-only-passed', 'files': len(FILES),
                  'rust_typechecked': False, 'network_executed': False,
                  'media_presented': False, 'transport_patch': 'deferred-after-63'}, indent=2))
