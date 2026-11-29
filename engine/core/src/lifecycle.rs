// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::{Error, Result};
use crate::session::{self, Snapshot, Worker, CONNECT_TIMEOUT};
use oreach_mini_backend::{copy_identity, failure, Failure, MiniBackend};
use ornova::{DirectSession, Identity};
use serde_json::Value;
use std::sync::{
    atomic::{AtomicBool, Ordering},
    mpsc, Arc,
};
use std::thread;
use zeroize::Zeroizing;

pub fn listener(mut mini: MiniBackend, snapshot: Snapshot) -> Result<Worker> {
    let cancel = Arc::new(AtomicBool::new(false));
    let signal = cancel.clone();
    let (commands, receiver) = mpsc::sync_channel(8);
    let join = thread::Builder::new()
        .name("oreach-listener".into())
        .spawn(move || {
            while !signal.load(Ordering::Acquire) {
                // Ornova 在多次 accept 间保留握手状态，可短轮询响应停止。
                match mini.accept(session::POLL) {
                    Ok(session) => {
                        // 每个监听实例只承接一个会话，邀请及监听器随后立即销毁。
                        drop(mini);
                        if !signal.load(Ordering::Acquire) {
                            session::publish(&snapshot, session::connected(&session));
                            session::serve(session, receiver, signal, snapshot);
                        }
                        return;
                    }
                    Err(Failure::Timeout) => {}
                    Err(error) => {
                        if !signal.load(Ordering::Acquire) {
                            session::failed(&snapshot, &error.into());
                        }
                        return;
                    }
                }
            }
        })
        .map_err(|_| Error::io())?;
    Ok(Worker {
        cancel,
        commands,
        join,
    })
}

pub type ConnectResult = mpsc::Receiver<Result<Value>>;

pub fn connector(
    identity: &Identity,
    invite: String,
    snapshot: Snapshot,
) -> Result<(Worker, ConnectResult)> {
    let identity = copy_identity(identity)?;
    let invite = Zeroizing::new(invite);
    let cancel = Arc::new(AtomicBool::new(false));
    let signal = cancel.clone();
    let (commands, receiver) = mpsc::sync_channel(8);
    let (reply, result) = mpsc::sync_channel(1);
    let join = thread::Builder::new()
        .name("oreach-connect".into())
        .spawn(move || {
            let outcome = DirectSession::connect(identity, &invite, CONNECT_TIMEOUT)
                .map_err(failure)
                .map_err(Error::from);
            drop(invite);
            if signal.load(Ordering::Acquire) {
                let _ = reply.send(Err(Error::unavailable()));
                return;
            }
            match outcome {
                Ok(session) => {
                    let value = session::connected(&session);
                    session::publish(&snapshot, value.clone());
                    let _ = reply.send(Ok(value));
                    session::serve(session, receiver, signal, snapshot);
                }
                Err(error) => {
                    session::failed(&snapshot, &error);
                    let _ = reply.send(Err(error));
                }
            }
        })
        .map_err(|_| Error::io())?;
    Ok((
        Worker {
            cancel,
            commands,
            join,
        },
        result,
    ))
}
