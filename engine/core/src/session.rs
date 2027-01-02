// SPDX-License-Identifier: AGPL-3.0-only
use crate::diagnostic::{self, Frame};
use crate::error::{Error, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use oreach_mini_backend::{failure, Failure};
use ornova::{CancelHandle, DirectSession};
use serde_json::{json, Value};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    mpsc, Arc, Mutex,
};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

pub const POLL: Duration = Duration::from_millis(200);
pub const CONNECT_TIMEOUT: Duration = Duration::from_secs(12);
pub const PROBE_TIMEOUT: Duration = Duration::from_secs(3);
pub const WORKER_STOP_TIMEOUT: Duration = Duration::from_secs(10);
pub type Reply = mpsc::SyncSender<Result<Value>>;
pub type Snapshot = Arc<Mutex<Value>>;

pub fn publish(snapshot: &Snapshot, value: Value) {
    *snapshot.lock().unwrap_or_else(|e| e.into_inner()) = value;
}

pub fn failed(snapshot: &Snapshot, error: &Error) {
    publish(snapshot, json!({"status":"failed", "error":error}));
}

pub fn connected(session: &DirectSession) -> Value {
    json!({"session_id":session.session_id(), "peer_device_id":session.peer_device_id(),
        "peer_public_key":URL_SAFE_NO_PAD.encode(session.peer_public_key()),
        "protocol":ornova::PROTOCOL, "transport":ornova::TRANSPORT, "status":"connected"})
}

pub enum Command {
    Probe { message: String, reply: Reply },
}

/// 原生运行时结束时会取消自己的句柄。切换线路可以替换该句柄，外层主动停止则不可逆。
#[derive(Clone)]
pub struct TransportCancel(Arc<Mutex<Option<CancelHandle>>>);

impl From<CancelHandle> for TransportCancel {
    fn from(handle: CancelHandle) -> Self {
        Self(Arc::new(Mutex::new(Some(handle))))
    }
}

impl TransportCancel {
    pub fn cancel(&self) {
        if let Some(handle) = self.0.lock().unwrap_or_else(|e| e.into_inner()).take() {
            handle.cancel();
        }
    }

    pub fn replace(&self, next: CancelHandle) -> Result<()> {
        let mut slot = self.0.lock().unwrap_or_else(|e| e.into_inner());
        let Some(current) = slot.as_mut() else {
            next.cancel();
            return Err(Error::new("cancelled", "连接已取消"));
        };
        current.cancel();
        *current = next;
        Ok(())
    }
}

pub struct Worker {
    pub cancel: Arc<AtomicBool>,
    pub transport_cancel: TransportCancel,
    pub commands: mpsc::SyncSender<Command>,
    pub join: JoinHandle<()>,
}

impl Worker {
    pub fn stop(self) -> Result<()> {
        self.cancel.store(true, Ordering::Release);
        self.transport_cancel.cancel();
        let deadline = Instant::now() + WORKER_STOP_TIMEOUT;
        while !self.join.is_finished() {
            if Instant::now() >= deadline {
                return Err(Error::timeout());
            }
            std::thread::sleep(Duration::from_millis(2));
        }
        self.join.join().map_err(|_| Error::io())
    }
}

struct Pending {
    id: [u8; 16],
    message: String,
    started: Instant,
    reply: Reply,
}

/// 两端均可发起诊断；每次响应都来自经过 Ornova 验证、解密的网络报文。
pub fn serve(
    mut session: DirectSession,
    commands: mpsc::Receiver<Command>,
    cancel: Arc<AtomicBool>,
    snapshot: Snapshot,
) {
    let mut pending: Option<Pending> = None;
    let mut failure_reason = None;
    while !cancel.load(Ordering::Acquire) {
        match commands.try_recv() {
            Ok(Command::Probe { message, reply }) => {
                if pending.is_some() {
                    let _ = reply.send(Err(Error::new("unavailable", "已有诊断请求正在等待响应")));
                } else {
                    let request = diagnostic::nonce().and_then(|id| {
                        let bytes = diagnostic::encode(&Frame::Probe {
                            id,
                            message: message.clone(),
                        })?;
                        session.send(&bytes).map_err(failure).map_err(Error::from)?;
                        Ok(id)
                    });
                    match request {
                        Ok(id) => {
                            pending = Some(Pending {
                                id,
                                message,
                                started: Instant::now(),
                                reply,
                            })
                        }
                        Err(error) => {
                            let _ = reply.send(Err(error));
                        }
                    }
                }
            }
            Err(mpsc::TryRecvError::Disconnected) => break,
            Err(mpsc::TryRecvError::Empty) => {}
        }
        match session.recv(POLL) {
            Ok(bytes) => match diagnostic::decode(&bytes) {
                Ok(Frame::Probe { id, message }) => {
                    let response =
                        diagnostic::encode(&Frame::Reply { id, message }).and_then(|bytes| {
                            session.send(&bytes).map_err(failure).map_err(Error::from)
                        });
                    if let Err(error) = response {
                        failure_reason = Some(error);
                        break;
                    }
                }
                Ok(Frame::Reply { id, message }) => {
                    if pending
                        .as_ref()
                        .is_some_and(|p| p.id == id && p.message == message)
                    {
                        let p = pending.take().expect("已检查待响应请求");
                        let _ = p.reply.send(Ok(json!({"message":message,"rtt_ms":p.started.elapsed().as_secs_f64()*1000.0})));
                    }
                }
                Ok(Frame::Close) => {
                    failure_reason = Some(Error::unavailable());
                    break;
                }
                Err(error) => {
                    failure_reason = Some(error);
                    break;
                }
            },
            Err(error) => {
                let kind = failure(error);
                if kind != Failure::Timeout {
                    failure_reason = Some(kind.into());
                    break;
                }
            }
        }
        if pending
            .as_ref()
            .is_some_and(|p| p.started.elapsed() >= PROBE_TIMEOUT)
        {
            if let Some(p) = pending.take() {
                let _ = p.reply.send(Err(Error::timeout()));
            }
            failure_reason = Some(Error::timeout());
            break;
        }
    }
    // 诊断关闭同样走已认证的 DATA；socket 的释放由会话所有权保证。
    if let Ok(bytes) = diagnostic::encode(&Frame::Close) {
        let _ = session.send(&bytes);
    }
    if let Some(p) = pending {
        let _ = p.reply.send(Err(Error::unavailable()));
    }
    while let Ok(Command::Probe { reply, .. }) = commands.try_recv() {
        let _ = reply.send(Err(Error::unavailable()));
    }
    if !cancel.load(Ordering::Acquire) {
        failed(
            &snapshot,
            &failure_reason.unwrap_or_else(Error::unavailable),
        );
    }
}

#[cfg(test)]
mod transport_cancel_tests {
    use super::*;

    #[test]
    fn native_failure_allows_replacement_but_worker_stop_is_final() {
        let direct = CancelHandle::new();
        let worker = TransportCancel::from(direct.clone());
        let signal = worker.clone();
        direct.cancel();
        let relay = CancelHandle::new();
        signal.replace(relay.clone()).unwrap();
        assert!(!relay.is_cancelled());
        worker.cancel();
        assert!(relay.is_cancelled());
        let late = CancelHandle::new();
        assert_eq!(signal.replace(late.clone()).unwrap_err().code, "cancelled");
        assert!(late.is_cancelled());
    }
}
