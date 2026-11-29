// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control,
    error::{error, io_error, ornova_error, would_block},
    ports::address,
    route::{RouteState, Transport},
    runtime::{Stop, IO_BUDGET, POLL},
    tailnet::{self, TailnetBinding},
};
use oreach_media_api::{BackendEvent, MediaChannel, MediaErrorCode as Code, MediaResult};
use ornova::{MediaRecvStream, MediaSendStream, MediaStream};
use std::{
    io::{Read, Write},
    net::{Shutdown, TcpListener, TcpStream},
    sync::{atomic::Ordering, Arc},
    time::{Duration, Instant},
};

struct Slot(Arc<RouteState>);
impl Drop for Slot {
    fn drop(&mut self) {
        self.0.active_tcp.fetch_sub(1, Ordering::AcqRel);
    }
}
fn slot(state: &Arc<RouteState>) -> MediaResult<Slot> {
    state
        .active_tcp
        .fetch_update(Ordering::AcqRel, Ordering::Acquire, |n| {
            (n < 16).then_some(n + 1)
        })
        .map_err(|_| error(Code::Busy, "TCP并发连接上限为16"))?;
    Ok(Slot(state.clone()))
}
pub(crate) fn listen_local(
    state: Arc<RouteState>,
    listeners: Vec<(MediaChannel, TcpListener)>,
) -> MediaResult<()> {
    for (channel, listener) in listeners {
        let route = state.clone();
        state.jobs.spawn(&state.stop, move || {
            while route.check().is_ok() {
                match listener.accept() {
                    Ok((local, source)) if source.ip().is_loopback() => {
                        let Ok(permit) = slot(&route) else { continue };
                        let worker = route.clone();
                        let result = route.jobs.spawn(&route.stop, move || {
                            let _permit = permit;
                            report(&worker, connect(&worker, channel, local));
                        });
                        if let Err(err) = result {
                            route.fail(err);
                        }
                    }
                    Ok(_) => {}
                    Err(err) if would_block(&err) => route.stop.wait(POLL),
                    Err(err) => {
                        route.fail(io_error(err));
                        break;
                    }
                }
            }
        })?;
    }
    Ok(())
}
fn report(state: &RouteState, result: MediaResult<()>) {
    if let Err(err) = result {
        if !state.stop.is_set() {
            if err.code == Code::Unsupported {
                state.fail(err);
            } else {
                state
                    .operation
                    .events
                    .emit(&state.descriptor.context, BackendEvent::Error(err));
            }
        }
    }
}
fn connect(state: &Arc<RouteState>, channel: MediaChannel, local: TcpStream) -> MediaResult<()> {
    state.check()?;
    let header = control::tcp_header(&state.descriptor.context, channel)?;
    match &*state.transport {
        Transport::Quic(q) => {
            let mut stream = q
                .session
                .open_bi(Duration::from_millis(250))
                .map_err(ornova_error)?;
            let cancel = stream.cancel_handle();
            let _hook = state.stop.hook(move || cancel.cancel());
            state.check()?;
            stream.write(&header).map_err(ornova_error)?;
            bridge_quic(state, local, stream, Vec::new())
        }
        Transport::Tailnet(binding) => {
            let socket = binding.dial(channel, state)?;
            let closer = socket.clone();
            let _hook = state.stop.hook(move || {
                let _ = closer.close();
            });
            tailnet::write_all(&socket, &header)?;
            bridge_tailnet(state, local, socket, binding.clone(), Vec::new())
        }
    }
}
pub(crate) fn accept_quic(
    state: Arc<RouteState>,
    channel: MediaChannel,
    stream: MediaStream,
    pending: Vec<u8>,
) {
    let Ok(permit) = slot(&state) else { return };
    let worker = state.clone();
    let cancel = stream.cancel_handle();
    let hook = state.stop.hook(move || cancel.cancel());
    if let Err(err) = state.jobs.spawn(&state.stop, move || {
        let _permit = permit;
        let _hook = hook;
        let result = (|| {
            worker.check()?;
            let local = TcpStream::connect_timeout(
                &address(&worker.descriptor.endpoint, channel),
                Duration::from_millis(250),
            )
            .map_err(io_error)?;
            worker.check()?;
            bridge_quic(&worker, local, stream, pending)
        })();
        report(&worker, result);
    }) {
        state.fail(err);
    }
}
pub(crate) fn accept_tailnet(
    state: Arc<RouteState>,
    channel: MediaChannel,
    socket: oreach_tunnel::Socket,
) {
    let Ok(permit) = slot(&state) else { return };
    let worker = state.clone();
    let closer = socket.clone();
    let hook = state.stop.hook(move || {
        let _ = closer.close();
    });
    if let Err(err) = state.jobs.spawn(&state.stop, move || {
        let _permit = permit;
        let _hook = hook;
        let result = (|| {
            let Transport::Tailnet(binding) = &*worker.transport else {
                unreachable!()
            };
            let (header, pending) = tailnet::header(&socket, binding)?;
            header.validate_for(&worker.descriptor.context)?;
            if header.channel != channel {
                return Err(error(
                    Code::InvalidInput,
                    "TCP头通道与Tailnet监听端口不一致",
                ));
            }
            worker.check()?;
            let local = TcpStream::connect_timeout(
                &address(&worker.descriptor.endpoint, channel),
                Duration::from_millis(250),
            )
            .map_err(io_error)?;
            worker.check()?;
            bridge_tailnet(&worker, local, socket.clone(), binding.clone(), pending)
        })();
        let _ = socket.close();
        report(&worker, result);
    }) {
        state.fail(err);
    }
}
enum SendHalf {
    Quic(MediaSendStream),
    Tailnet(oreach_tunnel::Socket),
}
enum RecvHalf {
    Quic(MediaRecvStream),
    Tailnet(oreach_tunnel::Socket, TailnetBinding),
}
impl SendHalf {
    fn write(&mut self, bytes: &[u8]) -> MediaResult<()> {
        match self {
            Self::Quic(tx) => tx.write(bytes).map_err(ornova_error),
            Self::Tailnet(tx) => tailnet::write_all(tx, bytes),
        }
    }
    fn finish(&mut self) -> MediaResult<()> {
        match self {
            Self::Quic(tx) => tx.finish().map_err(ornova_error),
            Self::Tailnet(tx) => tailnet::finish(tx),
        }
    }
}
impl RecvHalf {
    fn read(&mut self) -> MediaResult<Option<Vec<u8>>> {
        match self {
            Self::Quic(rx) => rx.read(POLL).map_err(ornova_error),
            Self::Tailnet(rx, binding) => tailnet::read(rx, binding),
        }
    }
}
fn bridge_quic(
    state: &Arc<RouteState>,
    local: TcpStream,
    stream: MediaStream,
    pending: Vec<u8>,
) -> MediaResult<()> {
    let abort = Arc::new(Stop::default());
    let cancel = stream.cancel_handle();
    let _hook = abort.hook(move || cancel.cancel());
    let (tx, rx) = stream.split();
    bridge(
        state,
        local,
        SendHalf::Quic(tx),
        RecvHalf::Quic(rx),
        pending,
        abort,
    )
}
fn bridge_tailnet(
    state: &Arc<RouteState>,
    local: TcpStream,
    socket: oreach_tunnel::Socket,
    binding: TailnetBinding,
    pending: Vec<u8>,
) -> MediaResult<()> {
    let abort = Arc::new(Stop::default());
    let closer = socket.clone();
    let _hook = abort.hook(move || {
        let _ = closer.close();
    });
    let result = bridge(
        state,
        local,
        SendHalf::Tailnet(socket.clone()),
        RecvHalf::Tailnet(socket.clone(), binding),
        pending,
        abort,
    );
    let _ = socket.close();
    result
}
fn bridge(
    state: &Arc<RouteState>,
    mut local: TcpStream,
    mut tx: SendHalf,
    mut rx: RecvHalf,
    pending: Vec<u8>,
    abort: Arc<Stop>,
) -> MediaResult<()> {
    local.set_read_timeout(Some(POLL)).map_err(io_error)?;
    local.set_write_timeout(Some(POLL)).map_err(io_error)?;
    local.set_nodelay(true).map_err(io_error)?;
    let closer = local.try_clone().map_err(io_error)?;
    let _local_hook = abort.hook(move || {
        let _ = closer.shutdown(Shutdown::Both);
    });
    let cancel = abort.clone();
    let _route_hook = state.stop.hook(move || cancel.cancel());
    let mut writer = local.try_clone().map_err(io_error)?;
    let upload_abort = abort.clone();
    std::thread::scope(|scope| {
        let upload = scope.spawn(|| {
            let result = (|| {
                let mut buffer = [0u8; 16384];
                while !upload_abort.is_set() {
                    state.check()?;
                    match local.read(&mut buffer) {
                        Ok(0) => return tx.finish(),
                        Ok(n) => tx.write(&buffer[..n])?,
                        Err(err) if would_block(&err) => {}
                        Err(err) => return Err(io_error(err)),
                    }
                }
                Err(error(Code::Cancelled, "TCP复制已取消"))
            })();
            if result.is_err() {
                upload_abort.cancel();
            }
            result
        });
        let download = (|| {
            write_local(state, &abort, &mut writer, &pending)?;
            while !abort.is_set() {
                state.check()?;
                match rx.read() {
                    Ok(Some(bytes)) => write_local(state, &abort, &mut writer, &bytes)?,
                    Ok(None) => {
                        writer.shutdown(Shutdown::Write).map_err(io_error)?;
                        return Ok(());
                    }
                    Err(err) if err.code == Code::Timeout => {}
                    Err(err) => return Err(err),
                }
            }
            Err(error(Code::Cancelled, "TCP复制已取消"))
        })();
        if download.is_err() {
            abort.cancel();
        }
        let uploaded = upload
            .join()
            .unwrap_or_else(|_| Err(error(Code::Internal, "TCP复制线程异常")));
        // 一方向FIN成功不取消另一方向，等待另一端自己的FIN。
        uploaded.and(download)
    })
}
fn write_local(
    state: &RouteState,
    abort: &Stop,
    socket: &mut TcpStream,
    bytes: &[u8],
) -> MediaResult<()> {
    let mut offset = 0;
    let start = Instant::now();
    while offset < bytes.len() {
        state.check()?;
        if abort.is_set() {
            return Err(error(Code::Cancelled, "TCP写入已取消"));
        }
        if start.elapsed() >= IO_BUDGET {
            return Err(error(Code::Timeout, "本地TCP写入超时"));
        }
        match socket.write(&bytes[offset..]) {
            Ok(0) => return Err(error(Code::TransportClosed, "本地TCP已关闭")),
            Ok(n) => offset += n,
            Err(err) if would_block(&err) => {}
            Err(err) => return Err(io_error(err)),
        }
    }
    Ok(())
}
