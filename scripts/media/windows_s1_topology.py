# SPDX-License-Identifier: AGPL-3.0-only
"""拒绝已证实的生产固定端口冲突，保存源码依据供原 owner 接续。"""
import hashlib
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def inspect_topology(root=ROOT):
    paths = {
        'assembly': 'engine/ffi/src/assembly/windows.rs',
        'worker': 'engine/core/src/media_manager/worker.rs',
        'host': 'engine/host/windows/src/config.rs',
        'ports': 'engine/media-transport/src/ports.rs',
    }
    sources = {key: (root / path).read_text(encoding='utf-8') for key, path in paths.items()}
    start = sources['worker'].index('StartSpec::Client(r) => {')
    stop = sources['worker'].index('(r.offer.clone(), endpoint, Some(r))', start)
    client = sources['worker'][start:stop]
    hardcoded = bool(re.search(r'LocalGameStreamEndpoint::from_base\(\s*std::net::Ipv4Addr::LOCALHOST.into\(\),\s*r.offer.base_port', client))
    collision = (hardcoded and 'bind_address = 127.0.0.1' in sources['host'] and
                 'Some(Reservation::bind(&state.descriptor.endpoint)?)' in sources['ports'])
    return dict(status='blocked' if collision else 'requires-runtime-endpoint-verification',
                code='same-machine-loopback-port-collision' if collision else None,
                detail=('Sunshine 与 client 代理绑定相同 127.0.0.1/offer.base_port 六通道；需 core/FFI/route owner 提供真实独立本地端点'
                        if collision else '源码未命中已知固定端点冲突；仍须核双端实际 QUIC 路由与独立本地端点'),
                source_files={paths[key]: hashlib.sha256(text.encode()).hexdigest() for key, text in sources.items()})


def require_topology(root=ROOT):
    result = inspect_topology(root)
    if result['status'] == 'blocked':
        raise ValueError(result['code'] + ': ' + result['detail'])
    return result
