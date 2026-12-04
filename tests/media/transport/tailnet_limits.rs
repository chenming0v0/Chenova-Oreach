// SPDX-License-Identifier: AGPL-3.0-only
use super::{nodes, support::*};
use oreach_media_api::*;
use oreach_media_transport::GameStreamProxy;
use std::{
    net::{TcpListener, UdpSocket},
    thread,
    time::{Duration, Instant},
};

#[test]
#[ignore = "仅云端真实Tailnet MTU与operation取消"]
fn tailnet_mtu_and_operation_cancel_release_six_ports() {
    let (hn, cn, hb, cb) = nodes();
    let (hl, _) = lease("tailnet-limit-63", &hb.peer_id, None);
    let (cl, _) = lease("tailnet-limit-63", &cb.peer_id, None);
    let host = GameStreamProxy::new_tailnet(hb, hl.clone(), requirements()).unwrap();
    let client = GameStreamProxy::new_tailnet(cb, cl.clone(), requirements()).unwrap();
    let endpoints = Endpoints::bind(48000);
    let base = endpoints.base;
    for (wire, oversized) in [(103, false), (104, true)] {
        let (op, _) = operation();
        let hr = run(host.open(
            hl.clone(),
            request(
                &hl,
                MediaRole::Host,
                RouteKind::Tailnet,
                "127.0.0.1",
                base,
                wire,
            ),
            op,
        ))
        .unwrap();
        let (op, events) = operation();
        let cancel = op.cancellation.clone();
        let cr = run(client.open(
            cl.clone(),
            request(
                &cl,
                MediaRole::Client,
                RouteKind::Tailnet,
                "127.0.0.2",
                base,
                wire,
            ),
            op,
        ))
        .unwrap();
        let start = Instant::now();
        if oversized {
            let len = client.mtu_plan().max_udp_payload + 1;
            UdpSocket::bind("127.0.0.1:0")
                .unwrap()
                .send_to(&vec![0; len], ("127.0.0.2", base + 9))
                .unwrap();
            loop {
                if let Some(err) = events
                    .0
                    .lock()
                    .unwrap()
                    .iter()
                    .find(|e| e.code == MediaErrorCode::MtuUnsupported)
                {
                    assert!(err.detail.contains(&format!("captured_udp={len}")));
                    break;
                }
                assert!(start.elapsed() < Duration::from_secs(2));
                thread::sleep(Duration::from_millis(5));
            }
            assert_eq!(client.statistics(&cr).unwrap().oversize[0], 1);
        } else {
            cancel.cancel();
            while cr.validate().is_ok() {
                assert!(start.elapsed() < Duration::from_secs(2));
                thread::yield_now();
            }
        }
        run(client.close(cr)).unwrap();
        run(host.close(hr)).unwrap();
        assert!(start.elapsed() < Duration::from_secs(2));
        for port in &ports(base)[..3] {
            TcpListener::bind(("127.0.0.2", *port)).unwrap();
        }
        for port in &ports(base)[3..] {
            UdpSocket::bind(("127.0.0.2", *port)).unwrap();
        }
    }
    run(client.shutdown()).unwrap();
    run(host.shutdown()).unwrap();
    cn.stop(10000).unwrap();
    hn.stop(10000).unwrap();
}
