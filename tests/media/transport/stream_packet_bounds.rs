// SPDX-License-Identifier: AGPL-3.0-only
use super::{stream_epoch_support::*, support::*};
use oreach_media_api::*;
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use std::{sync::Arc, thread, time::{Duration, Instant}};

pub fn production_requirements() -> DatagramRequirements {
    DatagramRequirements {
        video_overhead: 64,
        max_audio_payload: 1320,
        max_control_payload: 900,
        requested_video_packet_size: 1024,
    }
}

fn production_pair() -> Pair {
    let (host_session, client_session, id, hp, cp) = quic_pair();
    let deadline = Instant::now() + BUDGET;
    for session in [&host_session, &client_session] {
        while session.max_datagram_size().unwrap() != 1414 {
            assert!(Instant::now() < deadline, "真实QUIC未探测到1414应用容量");
            thread::sleep(Duration::from_millis(10));
        }
    }
    let (host_lease, host_guard) = lease(&id, &hp, Some(host_session.clone()));
    let (client_lease, client_guard) = lease(&id, &cp, Some(client_session.clone()));
    let events = Arc::new(EpochEvents::default());
    let host = GameStreamProxy::new_quic_with_stream_control(
        host_session.clone(), host_lease.clone(), production_requirements(), config(&events),
    ).unwrap();
    let client = GameStreamProxy::new_quic_with_stream_control(
        client_session.clone(), client_lease.clone(), production_requirements(), config(&events),
    ).unwrap();
    Pair { host, client, host_lease, client_lease, host_guard, client_guard, host_session, client_session }
}

#[test]
#[ignore = "仅真正云端执行生产长度fixture及双向QUIC路径超限"]
fn quic_production_bounds_and_runtime_capacity_bidirectional() {
    cloud();
    for host_sends_oversize in [false, true] {
        let pair = production_pair();
        let endpoints = Endpoints::bind(45000);
        let (host, client, events) = pair.open(endpoints.base, 438);
        for proxy in [&pair.host, &pair.client] {
            let plan = proxy.mtu_plan();
            assert_eq!((plan.max_datagram_size, plan.max_udp_payload, plan.video_packet_size), (1414, 1396, 1024));
        }
        let mut sources = Vec::new();
        let mut host_sources = Vec::new();
        for (index, lengths) in [vec![20, 1040], vec![900], vec![20, 1308, 1320, 1321, 1396]].iter().enumerate() {
            let source = native();
            let mut host_source = None;
            for &length in lengths {
                // 验证代理按字节双向交付；这些载荷是fixture，不是生产编码器输出。
                let payload: Vec<u8> = (0..length).map(|n| (n % 251) as u8).collect();
                host_source = Some(exchange(&source, &endpoints.udp[index], ports(endpoints.base)[index + 3], &payload));
            }
            sources.push(source);
            host_sources.push(host_source.unwrap());
        }
        assert!(events.0.lock().unwrap().is_empty());
        // 生产音频声明1320不等于路径上限：1414减18得到1396，1397才超限。
        if host_sends_oversize {
            endpoints.udp[2].send_to(&vec![7; 1397], host_sources[2]).unwrap();
        } else {
            sources[2].send_to(&vec![7; 1397], ("127.0.0.2", endpoints.base + 11)).unwrap();
        }
        let deadline = Instant::now() + BUDGET;
        while events.0.lock().unwrap().is_empty() {
            assert!(Instant::now() < deadline, "超限未产生会话错误");
            thread::sleep(Duration::from_millis(10));
        }
        let errors = events.0.lock().unwrap();
        assert_eq!(errors[0].code, MediaErrorCode::MtuUnsupported);
        assert!(errors[0].detail.contains("1397"));
        drop(errors);
        if host_sends_oversize {
            assert!(host.validate().is_err());
            quiet_udp(&sources[2]);
        } else {
            assert!(client.validate().is_err());
            quiet_udp(&endpoints.udp[2]);
        }
        println!("production-boundary: direction={} capacity=1414 envelope=18 accepted=1396 rejected=1397 fixture=true", if host_sends_oversize { "host_to_client" } else { "client_to_host" });
        run(pair.client.close(client)).unwrap();
        run(pair.host.close(host)).unwrap();
        released_ports(endpoints.base);
    }
}
