// SPDX-License-Identifier: AGPL-3.0-only
#![cfg(windows)]
use oreach_host_windows::*;
use oreach_media_api::*;
use std::{
    num::NonZeroU64,
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
};

struct Guard(AtomicBool);
impl Cancellation for Guard {
    fn cancel(&self) {
        self.0.store(true, Ordering::Release);
    }
    fn is_cancelled(&self) -> bool {
        self.0.load(Ordering::Acquire)
    }
}
impl LeaseGuard for Guard {
    fn validate(&self, _: &LeaseDescriptor) -> MediaResult<()> {
        if self.is_cancelled() {
            Err(MediaError {
                code: MediaErrorCode::Unauthorized,
                stage: MediaStage::Authorization,
                detail: "测试租约已撤销".into(),
                retryable: false,
                upstream_code: None,
            })
        } else {
            Ok(())
        }
    }
}
struct Events;
impl BackendEvents for Events {
    fn emit(&self, _: &MediaContext, _: BackendEvent) {}
}
struct Routes;
impl GameStreamRoute for Routes {
    fn open(
        &self,
        _: Arc<SessionLease>,
        _: RouteOpenRequest,
        _: OperationContext,
    ) -> MediaFuture<'_, Arc<RouteLease>> {
        unreachable!()
    }
    fn close(&self, _: Arc<RouteLease>) -> MediaFuture<'_, ()> {
        Box::pin(async { Ok(()) })
    }
}
fn context() -> MediaContext {
    MediaContext {
        media_id: MediaSessionId(NonZeroU64::new(1).unwrap()),
        wire_media_id: WireMediaId(NonZeroU64::new(2).unwrap()),
        session_id: "cloud-lifecycle".into(),
        generation: Generation(NonZeroU64::new(3).unwrap()),
    }
}

#[test]
fn revoked_lease_and_cancelled_prepare_never_spawn() {
    let host = WindowsHost::new(
        HostPaths::new(
            &PathBuf::from("C:/missing-install"),
            &PathBuf::from("C:/missing-state"),
        )
        .unwrap(),
        Arc::new(Routes),
    )
    .unwrap();
    let guard = Arc::new(Guard(AtomicBool::new(false)));
    let ctx = context();
    let lease = Arc::new(
        SessionLease::from_authenticated(
            LeaseDescriptor {
                id: ctx.session_id.clone(),
                peer_device_id: "peer".into(),
                generation: ctx.generation,
            },
            guard.clone(),
        )
        .unwrap(),
    );
    guard.cancel();
    let request = HostPrepare {
        context: ctx.clone(),
        lease,
        endpoint: LocalGameStreamEndpoint::from_base("127.0.0.1".parse().unwrap(), 47989).unwrap(),
        options: HostOptions {
            display_id: "\\\\.\\DISPLAY1".into(),
            capture_id: None,
            audio: AudioMode::Muted,
            allow_input: false,
        },
    };
    let operation = OperationContext {
        operation_id: OperationId(NonZeroU64::new(1).unwrap()),
        cancellation: Arc::new(Guard(AtomicBool::new(false))),
        events: Arc::new(Events),
    };
    assert_eq!(
        futures_executor::block_on(host.prepare(request, operation))
            .unwrap_err()
            .code,
        MediaErrorCode::Unauthorized
    );
    assert!(host.prepared().is_none());
    futures_executor::block_on(host.stop(ctx.clone(), StopReason::User)).unwrap();
    futures_executor::block_on(host.stop(ctx, StopReason::User)).unwrap();
}

#[test]
fn paths_accept_chinese_spaces_and_require_absolute_roots() {
    let paths = HostPaths::new(
        &PathBuf::from("C:/测试 安装"),
        &PathBuf::from("C:/测试 用户数据"),
    )
    .unwrap();
    assert!(paths
        .sunshine
        .ends_with("resources/media/sunshine/sunshine.exe"));
    assert!(HostPaths::new(&PathBuf::from("relative"), &PathBuf::from("C:/state")).is_err());
}
