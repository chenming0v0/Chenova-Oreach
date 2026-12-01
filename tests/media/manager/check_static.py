# SPDX-License-Identifier: AGPL-3.0-only
"""纯源码/patch检查；不编译或运行任何媒体代码。"""
import ast
import hashlib
import json
import re
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
FILES = [ROOT / 'engine/core/src/media.rs']
FILES += list((ROOT / 'engine/core/src/media_manager').glob('*.rs'))
FILES += list((ROOT / 'engine/ffi/src').rglob('*.rs'))
FILES += list((ROOT / 'engine/ffi/tests').glob('media*.rs'))
FILES += [p for p in Path(__file__).parent.rglob('*') if p.is_file()]
FILES += [p for p in (ROOT / 'engine/native/registry').rglob('*') if p.is_file()]
for path in FILES:
    raw = path.read_bytes()
    assert not raw.startswith(b'\xef\xbb\xbf') and b'\r' not in raw, path
    text = raw.decode('utf-8')
    assert text.endswith('\n'), path
    if path.suffix != '.patch':
        assert all(line.rstrip() == line for line in text.splitlines()), path
    if path.suffix == '.py':
        ast.parse(text, str(path))
    if path.suffix == '.json':
        json.loads(text)

sources = '\n'.join(p.read_text() for p in FILES if p.suffix == '.rs')
for operation in ('capabilities', 'host.prepare', 'client.start', 'pair', 'input', 'snapshot', 'events', 'cancel', 'stop', 'stream.change', 'stream.status'):
    assert '"media.' + operation + '"' in sources, operation
for symbol in ('register_surface', 'unregister_surface', 'acquire_surface', 'register_capture', 'unregister_capture', 'acquire_capture', 'release_platform_pin'):
    assert sources.count('pub unsafe extern "C" fn oreach_media_' + symbol + '_v1') == 1, symbol
assert 'Grant::MediaSession' in sources
assert 'Arc::ptr_eq(lease, &run.auth.lease)' in sources
assert 'auth.remote_offer.lock().unwrap().as_ref() != Some(&r.offer)' in sources
assert 'native_object' not in (ROOT / 'engine/core/src/media_manager/requests.rs').read_text()
assert 'PREFACE' not in (ROOT / 'engine/core/src/media_manager/control.rs').read_text()

# integration.patch保留历史交付，65已经合入；检查当前manifest与入口。
core = tomllib.loads((ROOT / 'engine/core/Cargo.toml').read_text())
ffi = tomllib.loads((ROOT / 'engine/ffi/Cargo.toml').read_text())
assert core['dependencies']['oreach-media-api']['path'] == '../media-api'
assert {'sync', 'macros'} <= set(core['dependencies']['tokio']['features'])
assert {'media_manager_lifecycle', 'media_manager_pairing', 'media_stream_change', 'media_stream_wire'} <= {t['name'] for t in core['test']}
assert ffi['target']['cfg(target_os = "android")']['dependencies']['jni'] == '=0.21.1'
entry = (ROOT / 'engine/core/src/lib.rs').read_text()
assert 'media_manager: Mutex<Option<media::MediaManager>>' in entry
assert 'self.media_request(operation, payload)' in entry
assert 'self.stop_media().is_err()' in entry
patch = (Path(__file__).parent / 'transport-integration.patch').read_text()
assert set(re.findall(r'^\+\+\+ b/(.+)$', patch, re.M)) == {
    'engine/media-transport/src/quic.rs', 'engine/media-transport/src/route.rs'}
print(json.dumps({'source_files': len(FILES), 'integration': 'applied-by-65',
                  'transport_patch': 'deferred-to-main-after-63',
                  'status': 'static-only-passed'}, ensure_ascii=False, indent=2))
