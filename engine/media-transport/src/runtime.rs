// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::error;
use oreach_media_api::{MediaErrorCode as Code, MediaFuture, MediaResult};
use std::{
    collections::BTreeMap,
    future::Future,
    pin::Pin,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Condvar, Mutex, MutexGuard, Weak,
    },
    task::{Context, Poll, Waker},
    thread::{self, JoinHandle},
    time::Duration,
};
pub(crate) const POLL: Duration = Duration::from_millis(10);
pub(crate) const IO_BUDGET: Duration = Duration::from_secs(3);
pub(crate) fn lock<T>(value: &Mutex<T>) -> MutexGuard<'_, T> {
    value.lock().unwrap_or_else(|poison| poison.into_inner())
}
#[derive(Default)]
pub(crate) struct Stop {
    stopped: AtomicBool,
    next: AtomicU64,
    hooks: Mutex<BTreeMap<u64, Box<dyn Fn() + Send + Sync>>>,
    gate: Mutex<()>,
    wake: Condvar,
}
impl Stop {
    pub fn is_set(&self) -> bool {
        self.stopped.load(Ordering::Acquire)
    }
    pub fn cancel(&self) {
        if !self.stopped.swap(true, Ordering::AcqRel) {
            let hooks = std::mem::take(&mut *lock(&self.hooks));
            self.wake.notify_all();
            for (_, hook) in hooks {
                hook();
            }
        }
    }
    pub fn wait(&self, duration: Duration) {
        let guard = lock(&self.gate);
        drop(
            self.wake
                .wait_timeout_while(guard, duration, |_| !self.is_set()),
        );
    }
    pub fn hook(self: &Arc<Self>, hook: impl Fn() + Send + Sync + 'static) -> Hook {
        let mut hooks = lock(&self.hooks);
        let id = self.next.fetch_add(1, Ordering::Relaxed);
        if self.is_set() {
            drop(hooks);
            hook();
        } else {
            hooks.insert(id, Box::new(hook));
        }
        Hook {
            stop: Arc::downgrade(self),
            id,
        }
    }
}
pub(crate) struct Hook {
    stop: Weak<Stop>,
    id: u64,
}
impl Drop for Hook {
    fn drop(&mut self) {
        if let Some(stop) = self.stop.upgrade() {
            lock(&stop.hooks).remove(&self.id);
        }
    }
}
#[derive(Default)]
pub(crate) struct Jobs(Mutex<Vec<JoinHandle<()>>>);
impl Jobs {
    pub fn spawn(&self, stop: &Stop, work: impl FnOnce() + Send + 'static) -> MediaResult<()> {
        let mut jobs = lock(&self.0);
        if stop.is_set() {
            return Err(error(Code::Cancelled, "路由已取消"));
        }
        let mut i = 0;
        while i < jobs.len() {
            if jobs[i].is_finished() {
                let _ = jobs.swap_remove(i).join();
            } else {
                i += 1;
            }
        }
        let job = thread::Builder::new()
            .name("media-route".into())
            .spawn(work)
            .map_err(crate::error::io_error)?;
        jobs.push(job);
        Ok(())
    }
    pub fn join(&self) -> MediaResult<()> {
        let jobs = std::mem::take(&mut *lock(&self.0));
        let mut failed = false;
        for job in jobs {
            failed |= job.join().is_err();
        }
        if failed {
            Err(error(Code::Internal, "媒体工作线程异常退出"))
        } else {
            Ok(())
        }
    }
}
struct Completion<T> {
    value: Option<MediaResult<T>>,
    waker: Option<Waker>,
}
struct Background<T>(Arc<Mutex<Completion<T>>>);
impl<T: Send + 'static> Future for Background<T> {
    type Output = MediaResult<T>;
    fn poll(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Self::Output> {
        let mut state = lock(&self.0);
        if let Some(value) = state.value.take() {
            Poll::Ready(value)
        } else {
            state.waker = Some(cx.waker().clone());
            Poll::Pending
        }
    }
}
// future 被丢弃不会丢失管理器内的资源所有权；close 仍可取消并等待回收。
pub(crate) fn background<T: Send + 'static>(
    work: impl FnOnce() -> MediaResult<T> + Send + 'static,
) -> MediaFuture<'static, T> {
    let state = Arc::new(Mutex::new(Completion {
        value: None,
        waker: None,
    }));
    let worker = state.clone();
    let spawned = thread::Builder::new()
        .name("media-operation".into())
        .spawn(move || {
            let value = std::panic::catch_unwind(std::panic::AssertUnwindSafe(work))
                .unwrap_or_else(|_| Err(error(Code::Internal, "媒体操作线程异常退出")));
            let mut state = lock(&worker);
            state.value = Some(value);
            let waker = state.waker.take();
            drop(state);
            if let Some(waker) = waker {
                waker.wake();
            }
        });
    if let Err(err) = spawned {
        lock(&state).value = Some(Err(crate::error::io_error(err)));
    }
    Box::pin(Background(state))
}
