// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control,
    error::{error, io_error, ornova_error, would_block},
    ports::address,
    route::{RouteState, Transport},
    runtime::{Stop, IO_BUDGET, POLL},
    stream_epoch::StreamRouteEpoch,
    tailnet::{self, TailnetBinding},
};
use oreach_media_api::{BackendEvent, MediaChannel, MediaErrorCode as Code, MediaResult};
use ornova::{MediaRecvStream, MediaSendStream, MediaStream};
use std::{
    io::{Read, Write},
    net::{Shutdown, TcpListener, TcpStream},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    time::{Duration, Instant},
};

struct Slot(Arc<StreamRouteEpoch>);
impl Drop for Slot {
    fn drop(&mut self) {
        self.0.active_tcp.fetch_sub(1, Ordering::AcqRel);
    }
}
fn slot(state: &Arc<StreamRouteEpoch>) -> MediaResult<Slot> {
    state
        .active_tcp
        .try_update(Ordering::AcqRel, Ordering::Acquire, |n| {
            (n < 16).then_some(n + 1)
        })
        .map_err(|_| error(Code::Busy, "TCP并发连接上限为16"))?;
    Ok(Slot(state.clone()))
}
pub(crate) fn listen_local(
    state: Arc<RouteState>,
    epoch: Arc<StreamRouteEpoch>,
    listeners: Vec<(MediaChannel, Arc<TcpListener>)>,
) -> MediaResult<()> {
    for (channel, listener) in listeners {
        let route = state.clone();
        let current = epoch.clone();
        epoch.jobs.spawn(&epoch.stop, move || {
            while current.check(&route).is_ok() {
                match listener.accept() {
                    Ok((local, source)) if source.ip().is_loopback() => {
                        let Ok(permit) = slot(&current) else { continue };
                        let worker = route.clone();
                        let connection = current.clone();
                        let result = current.jobs.spawn(&current.stop, move || {
                            let _permit = permit;
                            report(
                                &worker,
                                &connection,
                                channel,
                                connect(&worker, &connection, channel, local),
                            );
                        });
                        if let Err(err) = result {
                            if !current.stop.is_set() {
                                route.fail(err);
                            }
                        }
                    }
                    Ok(_) => {}
                    Err(err) if would_block(&err) => current.stop.wait(POLL),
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
fn report(
    state: &RouteState,
    epoch: &StreamRouteEpoch,
    channel: MediaChannel,
    result: MediaResult<()>,
) {
    let Err(err) = result else { return };
    if state.stop.is_set() || epoch.stop.is_set() {
        return;
    }
    if state.stream.profile == oreach_media_api::StreamControlProfile::StreamV2 {
        let session_closed = match &*state.transport {
            Transport::Quic(quic) => quic.session.is_closed(),
            Transport::Tailnet(_) => state.check().is_err(),
        };
        if !session_closed && matches!(err.code, Code::Cancelled | Code::TransportClosed) {
            // HTTP 和 HTTPS 按请求建立短连接，单次请求关闭不影响已授权媒体。
            if matches!(channel, MediaChannel::Http | MediaChannel::Https) {
                return;
            }
            // 对端先回收旧连接时，本端尚可能处于 drain；交给 manager 的代次窗口判断。
            state
                .stream
                .events
                .as_ref()
                .expect("v2构造提供代次事件接收者")
                .connection_closed(&epoch.key, channel, err);
        } else {
            state.fail(err);
        }
    } else if err.code == Code::Unsupported {
        state.fail(err);
    } else {
        state
            .operation
            .events
            .emit(&state.descriptor.context, BackendEvent::Error(err));
    }
}
fn connect(
    state: &Arc<RouteState>,
    epoch: &Arc<StreamRouteEpoch>,
    channel: MediaChannel,
    local: TcpStream,
) -> MediaResult<()> {
    epoch.check(state)?;
    let header = control::tcp_header_for(
        &epoch.key.context,
        channel,
        state.stream.profile,
        epoch.key.revision,
    )?;
    match &*state.transport {
        Transport::Quic(q) => {
            let mut stream = q
                .session
                .open_bi(Duration::from_millis(250))
                .map_err(ornova_error)?;
            let cancel = stream.cancel_handle();
            let _hook = epoch.stop.hook(move || cancel.cancel());
            epoch.check(state)?;
            stream.write(&header).map_err(ornova_error)?;
            bridge_quic(state, epoch, local, stream, Vec::new())
        }
        Transport::Tailnet(binding) => {
            let open = || {
                epoch.check(state)?;
                let socket = binding.dial(channel, state, &epoch.stop)?;
                let closer = socket.clone();
                let hook = epoch.stop.hook(move || {
                    let _ = closer.close();
                });
                if let Err(error) = tailnet::write_all(&socket, &header) {
                    let _ = socket.close();
                    return Err(error);
                }
                Ok((socket, hook))
            };
            // 只在传入本机业务字节前重试，避免把已发送的请求重放到另一条连接。
            let (socket, _hook) = match open() {
                Err(err)
                    if matches!(err.code, Code::Timeout | Code::Io | Code::TransportClosed) =>
                {
                    open()?
                }
                result => result?,
            };
            bridge_tailnet(state, epoch, local, socket, binding.clone(), Vec::new())
        }
    }
}
pub(crate) fn accept_quic(
    state: Arc<RouteState>,
    epoch: Arc<StreamRouteEpoch>,
    channel: MediaChannel,
    stream: MediaStream,
    pending: Vec<u8>,
) {
    let Ok(permit) = slot(&epoch) else { return };
    let worker = state.clone();
    let cancel = stream.cancel_handle();
    let hook = epoch.stop.hook(move || cancel.cancel());
    let current = epoch.clone();
    if let Err(err) = epoch.jobs.spawn(&epoch.stop, move || {
        let _permit = permit;
        let _hook = hook;
        let result = (|| {
            current.check(&worker)?;
            let local = TcpStream::connect_timeout(
                &address(&worker.descriptor.endpoint, channel),
                Duration::from_millis(250),
            )
            .map_err(io_error)?;
            current.check(&worker)?;
            bridge_quic(&worker, &current, local, stream, pending)
        })();
        report(&worker, &current, channel, result);
    }) {
        if !epoch.stop.is_set() {
            state.fail(err);
        }
    }
}
pub(crate) fn accept_tailnet(
    state: Arc<RouteState>,
    epoch: Arc<StreamRouteEpoch>,
    channel: MediaChannel,
    socket: oreach_tunnel::Socket,
) {
    let Ok(permit) = slot(&epoch) else { return };
    let worker = state.clone();
    let closer = socket.clone();
    let hook = epoch.stop.hook(move || {
        let _ = closer.close();
    });
    let current = epoch.clone();
    if let Err(err) = epoch.jobs.spawn(&epoch.stop, move || {
        let _permit = permit;
        let _hook = hook;
        let result = (|| {
            let Transport::Tailnet(binding) = &*worker.transport else {
                unreachable!()
            };
            let (header, pending) = match tailnet::header(&socket, binding, worker.stream.profile) {
                // 还没有绑定到媒体会话的连接可以被发送端丢弃并重拨。
                Err(err)
                    if matches!(
                        err.code,
                        Code::Cancelled | Code::Timeout | Code::TransportClosed | Code::Io
                    ) =>
                {
                    return Ok(())
                }
                result => result?,
            };
            // 旧头只结束这条旧连接，不能连接本地 host 或触发新 epoch 的会话错误。
            if header.revision != current.key.revision {
                return Ok(());
            }
            header.header.validate_for(&worker.descriptor.context)?;
            if header.header.channel != channel {
                return Err(error(
                    Code::InvalidInput,
                    "TCP头通道与Tailnet监听端口不一致",
                ));
            }
            current.check(&worker)?;
            let local = TcpStream::connect_timeout(
                &address(&worker.descriptor.endpoint, channel),
                Duration::from_millis(250),
            )
            .map_err(io_error)?;
            current.check(&worker)?;
            bridge_tailnet(
                &worker,
                &current,
                local,
                socket.clone(),
                binding.clone(),
                pending,
            )
        })();
        let _ = socket.close();
        report(&worker, &current, channel, result);
    }) {
        if !epoch.stop.is_set() {
            state.fail(err);
        }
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
    epoch: &Arc<StreamRouteEpoch>,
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
        epoch,
        local,
        SendHalf::Quic(tx),
        RecvHalf::Quic(rx),
        pending,
        abort,
    )
}
fn bridge_tailnet(
    state: &Arc<RouteState>,
    epoch: &Arc<StreamRouteEpoch>,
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
        epoch,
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
    epoch: &Arc<StreamRouteEpoch>,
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
    let _route_hook = epoch.stop.hook(move || cancel.cancel());
    let mut writer = local.try_clone().map_err(io_error)?;
    let upload_abort = abort.clone();
    let is_tailnet = matches!(&tx, SendHalf::Tailnet(_));
    let send_closed = AtomicBool::new(false);
    std::thread::scope(|scope| {
        let upload = scope.spawn(|| {
            let result = (|| {
                let mut buffer = [0u8; 16384];
                while !upload_abort.is_set() {
                    epoch.check(state)?;
                    match local.read(&mut buffer) {
                        Ok(0) => return tx.finish(),
                        Ok(n) => tx.write(&buffer[..n])?,
                        Err(err) if would_block(&err) => {}
                        Err(err) => return Err(connection_io_error(state, err)),
                    }
                }
                Err(error(Code::Cancelled, "TCP复制已取消"))
            })();
            if let Err(err) = &result {
                if is_tailnet && err.code == Code::TransportClosed {
                    // 写端可能先关闭，仍要把对端已经送出的应答交给本机。
                    send_closed.store(true, Ordering::Release);
                } else {
                    upload_abort.cancel();
                }
            }
            result
        });
        let mut received = !pending.is_empty();
        let mut drain_deadline = None;
        let download = (|| {
            write_local(state, epoch, &abort, &mut writer, &pending)?;
            while !abort.is_set() {
                epoch.check(state)?;
                if send_closed.load(Ordering::Acquire)
                    && Instant::now()
                        >= *drain_deadline.get_or_insert_with(|| Instant::now() + IO_BUDGET)
                {
                    return Err(error(Code::TransportClosed, "TCP写端关闭后未完成应答"));
                }
                match rx.read() {
                    Ok(Some(bytes)) => {
                        write_local(state, epoch, &abort, &mut writer, &bytes)?;
                        received |= !bytes.is_empty();
                    }
                    Ok(None) => {
                        return match writer.shutdown(Shutdown::Write) {
                            Ok(()) => Ok(()),
                            // 对端已结束发送，本地连接也可能已被关闭。
                            Err(err) if err.kind() == std::io::ErrorKind::NotConnected => Ok(()),
                            Err(err) => Err(io_error(err)),
                        };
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
        if send_closed.load(Ordering::Acquire) && received && download.is_ok() {
            return Ok(());
        }
        // 一方向FIN成功不取消另一方向；取消另一线程不能覆盖真正的复制错误。
        if download
            .as_ref()
            .is_err_and(|err| !matches!(err.code, Code::Cancelled | Code::TransportClosed))
        {
            return download;
        }
        uploaded.and(download)
    })
}
fn write_local(
    state: &RouteState,
    epoch: &StreamRouteEpoch,
    abort: &Stop,
    socket: &mut TcpStream,
    bytes: &[u8],
) -> MediaResult<()> {
    let mut offset = 0;
    let start = Instant::now();
    while offset < bytes.len() {
        epoch.check(state)?;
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
            Err(err) => return Err(connection_io_error(state, err)),
        }
    }
    Ok(())
}

fn connection_io_error(state: &RouteState, err: std::io::Error) -> oreach_media_api::MediaError {
    use std::io::ErrorKind;
    if state.stream.profile == oreach_media_api::StreamControlProfile::Legacy {
        return io_error(err);
    }
    match err.kind() {
        ErrorKind::ConnectionReset
        | ErrorKind::ConnectionAborted
        | ErrorKind::BrokenPipe
        | ErrorKind::NotConnected => error(Code::TransportClosed, "本地TCP连接已结束"),
        _ => io_error(err),
    }
}
