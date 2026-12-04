# SPDX-License-Identifier: AGPL-3.0-only
"""核生产 Windows 端点选择，拒绝同机固定冲突；实际路由仍由双端快照验收。"""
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
    worker = re.sub(r'\s+', '', re.sub(r'//[^\n]*', '', sources['worker']))
    start = worker.index('StartSpec::Client(r)=>{')
    stop = worker.index('(r.offer.clone(),endpoint,Some(r))', start)
    client = worker[start:stop]
    original = 'LocalGameStreamEndpoint::from_base(std::net::Ipv4Addr::LOCALHOST.into(),r.offer.base_port,)?'
    helper = ('fnclient_endpoint(base_port:u16)->MediaResult<LocalGameStreamEndpoint>{'
              'letaddress=ifcfg!(target_os="windows"){std::net::Ipv4Addr::new(127,0,0,2)}'
              'else{std::net::Ipv4Addr::LOCALHOST};'
              'LocalGameStreamEndpoint::from_base(address.into(),base_port)}')
    client_address = None
    if original in client:
        client_address = '127.0.0.1'
    elif 'letendpoint=client_endpoint(r.offer.base_port)?;' in client and helper in worker:
        client_address = '127.0.0.2'
    host_bound = ('bind_address = 127.0.0.1' in sources['host'] and
                  'Some(Reservation::bind(&state.descriptor.endpoint)?)' in sources['ports'])
    collision = host_bound and client_address == '127.0.0.1'
    code = ('same-machine-loopback-port-collision' if collision else
            'unrecognized-loopback-endpoint-selection' if client_address is None or not host_bound else None)
    return dict(status='blocked' if code else 'requires-runtime-endpoint-verification', code=code,
                client_address=client_address, host_address='127.0.0.1' if host_bound else None,
                detail=('Sunshine 与 client 代理绑定相同 127.0.0.1/offer.base_port 六通道' if collision else
                        '生产端点选择不符合已复审的 Windows 同 base 地址隔离合同' if code else
                        'Windows client 使用 127.0.0.2，host 使用 127.0.0.1；仍须核双端实际 QUIC 路由与六通道端点'),
                source_files={paths[key]: hashlib.sha256(text.encode()).hexdigest() for key, text in sources.items()})


def require_topology(root=ROOT):
    result = inspect_topology(root)
    if result['status'] == 'blocked':
        raise ValueError(result['code'] + ': ' + result['detail'])
    return result
