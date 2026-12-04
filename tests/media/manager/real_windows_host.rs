// SPDX-License-Identifier: AGPL-3.0-only
#![cfg(windows)]
use oreach_core::media::*;
use oreach_host_windows::{HostPaths, WindowsHost};
use oreach_media_api::*;
use oreach_media_transport::{DatagramRequirements, GameStreamProxy};
use std::{
    sync::Arc,
    time::{Duration, Instant},
};
struct LeaseCancel(Arc<SessionLease>);
impl Cancellation for LeaseCancel {
    fn cancel(&self) {}
    fn is_cancelled(&self) -> bool {
        self.0.is_cancelled()
    }
}
#[test]
#[ignore = "要求真正云端交互Windows、受控Sunshine包与实际显示器"]
fn real_host_prepare_stop_and_reconnect_through_manager() {
    assert_eq!(std::env::var("GITHUB_ACTIONS").as_deref(), Ok("true"));
    assert_eq!(
        std::env::var("RUNNER_ENVIRONMENT").as_deref(),
        Ok("github-hosted")
    );
    let install = std::path::PathBuf::from(
        std::env::var("OREACH_MEDIA_INSTALL_ROOT").expect("随包Sunshine绝对安装根"),
    );
    let state = std::path::PathBuf::from(std::env::var("RUNNER_TEMP").unwrap())
        .join("media-manager58-真实host");
    let base: u16 = std::env::var("OREACH_MEDIA_BASE_PORT")
        .unwrap_or_else(|_| "47989".into())
        .parse()
        .unwrap();
    let mut results = Vec::new();
    for _ in 0..2 {
        let engine = oreach_engine::Engine::new(None).unwrap();
        let info: serde_json::Value =
            serde_json::from_str(&engine.request("info".into(), "{}".into()).unwrap()).unwrap();
        use base64::Engine as _;
        let host_key: [u8; 32] = base64::engine::general_purpose::URL_SAFE_NO_PAD
            .decode(info["public_key"].as_str().unwrap())
            .unwrap()
            .try_into()
            .unwrap();
        let peer = ornova::Identity::generate().unwrap();
        let peer_key = peer.public_key();
        let mut invitation = engine
            .create_media_invitation("127.0.0.1:0".parse().unwrap(), None, peer_key, true)
            .unwrap();
        let invite = invitation.invite().unwrap();
        let client = std::thread::spawn(move || {
            ManualMediaInvitation::connect(
                peer,
                &invite,
                host_key,
                true,
                ornova::CancelHandle::new(),
                Duration::from_secs(10),
            )
            .unwrap()
        });
        let approved = invitation.accept(Duration::from_secs(10)).unwrap();
        let descriptor = approved.descriptor().clone();
        let remote = client.join().unwrap();
        let transport = engine.authorize_media(approved).unwrap();
        let accept = transport
            .incoming
            .take(
                Duration::from_secs(1),
                &LeaseCancel(transport.lease.clone()),
            )
            .unwrap();
        let proxy = Arc::new(
            GameStreamProxy::new_quic_readers(
                transport.session,
                transport.lease,
                DatagramRequirements {
                    video_overhead: 0,
                    max_audio_payload: 0,
                    max_control_payload: 0,
                    requested_video_packet_size: 1024,
                },
                accept,
                transport.datagrams,
            )
            .unwrap(),
        );
        // 本例只验证实际host准备与资源回收，尚未launch媒体，UDP载荷预算不用于流验收。
        let host = Arc::new(
            WindowsHost::new(HostPaths::new(&install, &state).unwrap(), proxy.clone()).unwrap(),
        );
        let bind = host.clone();
        let complete = host.clone();
        let close = proxy.clone();
        let display = host
            .capabilities()
            .displays
            .into_iter()
            .next()
            .expect("云端runner必须有实际显示器");
        engine
            .configure_media(MediaAdapters {
                host: Some(host.clone()),
                route: Some(proxy),
                close_transport: Some(Arc::new(move || {
                    let close = close.clone();
                    Box::pin(async move { close.shutdown().await })
                })),
                host_base_port: Some(base),
                route_kinds: vec![RouteKind::Quic],
                host_hooks: Some(Arc::new(HostHooks {
                    bind_route: Arc::new(move |context, route| bind.bind_route(context, route)),
                    pairing_completed: Arc::new(move |lease, message| {
                        let complete = complete.clone();
                        Box::pin(async move { complete.pairing_completed(lease, message).await })
                    }),
                })),
                ..Default::default()
            })
            .unwrap();
        let accepted: OperationAccepted = serde_json::from_str(
            &engine
                .request(
                    "media.host.prepare".into(),
                    serde_json::to_string(&HostPrepareRequest {
                        schema_version: SchemaVersion,
                        session_id: descriptor.id,
                        generation: descriptor.generation,
                        options: HostOptions {
                            display_id: display.display_id,
                            capture_id: None,
                            audio: AudioMode::Muted,
                            allow_input: true,
                        },
                    })
                    .unwrap(),
                )
                .unwrap(),
        )
        .unwrap();
        let target = serde_json::to_string(&MediaTarget {
            schema_version: SchemaVersion,
            media_id: accepted.media_id,
            generation: accepted.generation,
        })
        .unwrap();
        let deadline = Instant::now() + Duration::from_secs(60);
        loop {
            let s: MediaSnapshot = serde_json::from_str(
                &engine
                    .request("media.snapshot".into(), target.clone())
                    .unwrap(),
            )
            .unwrap();
            if let Some(e) = s.error {
                panic!("真实host失败：{e}");
            }
            if s.operation.state == OperationState::Succeeded {
                break;
            }
            assert!(Instant::now() < deadline);
            std::thread::sleep(Duration::from_millis(20));
        }
        let diagnostics = host.diagnostics();
        assert!(diagnostics["pid"].as_u64().is_some_and(|n| n > 0));
        assert!(host.prepared().is_some());
        engine.request("media.stop".into(), target.clone()).unwrap();
        let deadline = Instant::now() + Duration::from_secs(30);
        loop {
            let s: MediaSnapshot = serde_json::from_str(
                &engine
                    .request("media.snapshot".into(), target.clone())
                    .unwrap(),
            )
            .unwrap();
            if s.phase == MediaPhase::Closed {
                assert_eq!(s.statistics.frames_presented, 0);
                break;
            }
            assert!(Instant::now() < deadline, "停止未完成：{:?}", s.error);
            std::thread::sleep(Duration::from_millis(20));
        }
        assert!(host.prepared().is_none());
        engine.shutdown_media().unwrap();
        drop(host);
        drop(remote);
        let tcp = std::net::TcpListener::bind((std::net::Ipv4Addr::LOCALHOST, base))
            .expect("host端口必须回收");
        drop(tcp);
        results.push(serde_json::json!({"media_id":accepted.media_id,"generation":accepted.generation,"prepared":true,"closed":true,"port_released":true,"presented_frames":0}));
    }
    if let Ok(path) = std::env::var("OREACH_MEDIA_MANAGER_EVIDENCE") {
        std::fs::write(path,serde_json::to_vec_pretty(&serde_json::json!({"run_id":std::env::var("GITHUB_RUN_ID").unwrap(),"runs":results})).unwrap()).unwrap();
    }
}
