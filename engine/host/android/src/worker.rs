// SPDX-License-Identifier: AGPL-3.0-only
use oreach_media_api::*;
use std::{
    future::Future,
    pin::Pin,
    sync::{Arc, Mutex},
    task::{Context, Poll, Waker},
};
struct State<T> {
    value: Option<MediaResult<T>>,
    waker: Option<Waker>,
}
struct Job<T>(Arc<Mutex<State<T>>>);
impl<T> Future for Job<T> {
    type Output = MediaResult<T>;
    fn poll(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Self::Output> {
        let mut state = self.0.lock().unwrap();
        if let Some(value) = state.value.take() {
            Poll::Ready(value)
        } else {
            state.waker = Some(cx.waker().clone());
            Poll::Pending
        }
    }
}
pub fn run<T: Send + 'static>(
    work: impl FnOnce() -> MediaResult<T> + Send + 'static,
) -> MediaFuture<'static, T> {
    let shared = Arc::new(Mutex::new(State {
        value: None,
        waker: None,
    }));
    let worker = shared.clone();
    std::thread::spawn(move || {
        let value =
            std::panic::catch_unwind(std::panic::AssertUnwindSafe(work)).unwrap_or_else(|_| {
                Err(MediaError {
                    code: MediaErrorCode::Internal,
                    stage: MediaStage::HostPrepare,
                    detail: "Android host 工作线程异常".into(),
                    retryable: false,
                    upstream_code: None,
                })
            });
        let waker = {
            let mut state = worker.lock().unwrap();
            state.value = Some(value);
            state.waker.take()
        };
        if let Some(waker) = waker {
            waker.wake();
        }
    });
    Box::pin(Job(shared))
}
