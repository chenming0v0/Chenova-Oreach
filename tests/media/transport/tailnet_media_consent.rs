// SPDX-License-Identifier: AGPL-3.0-only
// 单独登记为oreach-core测试目标；保留原tailnet_routes五项门禁。
mod approved_transport_evidence;
#[path = "../../../engine/core/tests/support/tailnet_media.rs"]
mod consent;
mod support;
use oreach_media_api::*;
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use std::time::Duration;
use support::*;

fn production_requirements() -> DatagramRequirements {
    DatagramRequirements {
        max_audio_payload: 1400,
        max_control_payload: 1400,
        ..requirements()
    }
}

#[test]
#[ignore = "仅云端实际双Engine批准租约、六通道和FIN"]
fn tailnet_approved_lease_six_channels_fin_and_revocation() {
    let pair = consent::Pair::new();
    let (host_owner, client_owner) = pair.approved();
    let hl = host_owner.lease();
    let cl = client_owner.lease();
    let hb = host_owner.binding().unwrap();
    let hn = hb.node.clone();
    let ip = hb.local_ip.to_string();
    let host = GameStreamProxy::new_tailnet(hb, hl.clone(), production_requirements()).unwrap();
    let client = GameStreamProxy::new_tailnet(
        client_owner.binding().unwrap(),
        cl.clone(),
        production_requirements(),
    )
    .unwrap();
    let endpoints = Endpoints::bind(42000);
    let base = endpoints.base;
    let (op, host_events) = operation();
    let hr = run(host.open(
        hl.clone(),
        request(
            &hl,
            MediaRole::Host,
            RouteKind::Tailnet,
            "127.0.0.1",
            base,
            7901,
        ),
        op,
    ))
    .unwrap();
    let (op, client_events) = operation();
    let cr = run(client.open(
        cl.clone(),
        request(
            &cl,
            MediaRole::Client,
            RouteKind::Tailnet,
            "127.0.0.2",
            base,
            7901,
        ),
        op,
    ))
    .unwrap();
    let servers = endpoints.echo(true, vec![0, 1, 512, 1024, 1320, 1400]);
    let clients = six_clients(base, true, vec![0, 1, 512, 1024, 1320, 1400]);
    let clients = approved_transport_evidence::join_channels(clients);
    let servers = approved_transport_evidence::join_channels(servers);
    println!(
        "tailnet_approved_transport_evidence={}",
        serde_json::json!({
            "clients": clients,
            "servers": servers,
            "lengths": [0, 1, 512, 1024, 1320, 1400],
            "host": approved_transport_evidence::route_evidence(&host, &hr, &host_events),
            "client": approved_transport_evidence::route_evidence(&client, &cr, &client_events),
        })
    );
    assert!(
        clients
            .iter()
            .chain(&servers)
            .all(|value| value["passed"] == true),
        "已批准六通道回环失败；通道结果、路由错误及队列统计见上述证据"
    );
    client_owner.cancel();
    assert!(cl.validate().is_err());
    consent::wait(Duration::from_secs(5), || hl.validate().err());
    consent::wait(Duration::from_secs(5), || {
        (hr.validate().is_err() && cr.validate().is_err()).then_some(())
    });
    run(client.close(cr)).unwrap();
    run(host.close(hr)).unwrap();
    run(client.shutdown()).unwrap();
    run(host.shutdown()).unwrap();
    for port in &ports(base)[..3] {
        hn.listen_tcp(Some(&ip), *port, 1000)
            .unwrap()
            .close()
            .unwrap();
    }
    for port in &ports(base)[3..] {
        hn.listen_udp(Some(&ip), *port, 1000)
            .unwrap()
            .close()
            .unwrap();
    }
}

#[test]
#[ignore = "仅云端批准后真实端口冲突，清理全部已绑定端口"]
fn tailnet_approved_failure_releases_ports_and_old_lease_stays_revoked() {
    let pair = consent::Pair::new();
    let (host_owner, client_owner) = pair.approved();
    let binding = host_owner.binding().unwrap();
    let hn = binding.node.clone();
    let ip = binding.local_ip.to_string();
    let lease = host_owner.lease();
    let host =
        GameStreamProxy::new_tailnet(binding, lease.clone(), production_requirements()).unwrap();
    let endpoints = Endpoints::bind(45000);
    let base = endpoints.base;
    let conflict = hn.listen_tcp(Some(&ip), base + 21, 1000).unwrap();
    let (op, _) = operation();
    assert_eq!(
        run(host.open(
            lease.clone(),
            request(
                &lease,
                MediaRole::Host,
                RouteKind::Tailnet,
                "127.0.0.1",
                base,
                7902
            ),
            op
        ))
        .err()
        .unwrap()
        .code,
        MediaErrorCode::PortInUse
    );
    host_owner.cancel();
    conflict.close().unwrap();
    consent::wait(Duration::from_secs(5), || {
        client_owner.lease().validate().err()
    });
    for port in &ports(base)[..3] {
        hn.listen_tcp(Some(&ip), *port, 1000)
            .unwrap()
            .close()
            .unwrap();
    }
    for port in &ports(base)[3..] {
        hn.listen_udp(Some(&ip), *port, 1000)
            .unwrap()
            .close()
            .unwrap();
    }
    assert!(lease.validate().is_err());
    assert!(host_owner.binding().is_err());
    run(host.shutdown()).unwrap();
}
