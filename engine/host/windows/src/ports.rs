// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::{fail, io};
use oreach_media_api::*;
use std::{
    io::{Read, Write},
    mem::size_of,
    net::{Ipv4Addr, SocketAddr, TcpStream},
    time::{Duration, Instant},
};
use windows_sys::Win32::NetworkManagement::IpHelper::*;

/// IP Helper 返回内核所属 PID；不会把其他 Sunshine 的端口误认成本进程 Ready。
pub(crate) fn tcp_owned(pid: u32, port: u16) -> MediaResult<bool> {
    unsafe {
        let mut size = 0;
        GetExtendedTcpTable(
            std::ptr::null_mut(),
            &mut size,
            0,
            2,
            TCP_TABLE_OWNER_PID_LISTENER,
            0,
        );
        let mut storage = vec![0u32; (size as usize).div_ceil(4)];
        let code = GetExtendedTcpTable(
            storage.as_mut_ptr().cast(),
            &mut size,
            0,
            2,
            TCP_TABLE_OWNER_PID_LISTENER,
            0,
        );
        if code != 0 {
            return Err(io(
                MediaStage::HostPrepare,
                "读取 TCP 监听所属进程失败",
                std::io::Error::from_raw_os_error(code as i32),
            ));
        }
        let count = storage[0] as usize;
        if 4 + count * size_of::<MIB_TCPROW_OWNER_PID>() > size as usize {
            return Err(fail(
                MediaErrorCode::Internal,
                MediaStage::HostPrepare,
                "TCP 端口表长度无效",
            ));
        }
        let rows = std::slice::from_raw_parts(
            storage.as_ptr().add(1).cast::<MIB_TCPROW_OWNER_PID>(),
            count,
        );
        Ok(rows.iter().any(|r| {
            r.dwOwningPid == pid
                && u16::from_be(r.dwLocalPort as u16) == port
                && r.dwLocalAddr.to_ne_bytes() == [127, 0, 0, 1]
        }))
    }
}
pub(crate) fn udp_owned(pid: u32, port: u16) -> MediaResult<bool> {
    unsafe {
        let mut size = 0;
        GetExtendedUdpTable(
            std::ptr::null_mut(),
            &mut size,
            0,
            2,
            UDP_TABLE_OWNER_PID,
            0,
        );
        let mut storage = vec![0u32; (size as usize).div_ceil(4)];
        let code = GetExtendedUdpTable(
            storage.as_mut_ptr().cast(),
            &mut size,
            0,
            2,
            UDP_TABLE_OWNER_PID,
            0,
        );
        if code != 0 {
            return Err(io(
                MediaStage::HostPrepare,
                "读取 UDP 端口所属进程失败",
                std::io::Error::from_raw_os_error(code as i32),
            ));
        }
        let count = storage[0] as usize;
        if 4 + count * size_of::<MIB_UDPROW_OWNER_PID>() > size as usize {
            return Err(fail(
                MediaErrorCode::Internal,
                MediaStage::HostPrepare,
                "UDP 端口表长度无效",
            ));
        }
        let rows = std::slice::from_raw_parts(
            storage.as_ptr().add(1).cast::<MIB_UDPROW_OWNER_PID>(),
            count,
        );
        Ok(rows.iter().any(|r| {
            r.dwOwningPid == pid
                && u16::from_be(r.dwLocalPort as u16) == port
                && r.dwLocalAddr.to_ne_bytes() == [127, 0, 0, 1]
        }))
    }
}
pub(crate) fn serverinfo(
    endpoint: &LocalGameStreamEndpoint,
    check: impl Fn() -> MediaResult<()>,
) -> MediaResult<()> {
    check()?;
    let address = SocketAddr::new(Ipv4Addr::LOCALHOST.into(), endpoint.ports.http);
    let mut stream = TcpStream::connect_timeout(&address, Duration::from_millis(150))
        .map_err(|e| io(MediaStage::HostPrepare, "GameStream HTTP 尚未就绪", e))?;
    stream
        .set_read_timeout(Some(Duration::from_millis(100)))
        .map_err(|e| io(MediaStage::HostPrepare, "设置 HTTP 超时失败", e))?;
    stream
        .set_write_timeout(Some(Duration::from_millis(100)))
        .map_err(|e| io(MediaStage::HostPrepare, "设置 HTTP 超时失败", e))?;
    stream
        .write_all(b"GET /serverinfo HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
        .map_err(|e| io(MediaStage::HostPrepare, "请求 serverinfo 失败", e))?;
    let end = Instant::now() + Duration::from_millis(600);
    let mut response = Vec::new();
    let mut bytes = [0u8; 4096];
    while Instant::now() < end && response.len() < 65536 {
        check()?;
        match stream.read(&mut bytes) {
            Ok(0) => break,
            Ok(count) => response.extend_from_slice(&bytes[..count]),
            Err(error)
                if matches!(
                    error.kind(),
                    std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock
                ) =>
            {
                continue
            }
            Err(error) => return Err(io(MediaStage::HostPrepare, "读取 serverinfo 失败", error)),
        }
    }
    let response = String::from_utf8_lossy(&response);
    if !response.starts_with("HTTP/1.1 200") && !response.starts_with("HTTP/1.0 200") {
        return Err(fail(
            MediaErrorCode::NativeFailure,
            MediaStage::HostPrepare,
            "serverinfo 未返回 HTTP 200",
        ));
    }
    if !response.contains("status_code=\"200\"")
        || !response.contains("<hostname>Oreach</hostname>")
        || !response.contains(&format!("<HttpsPort>{}</HttpsPort>", endpoint.ports.https))
        || !response.contains(&format!(
            "<ExternalPort>{}</ExternalPort>",
            endpoint.ports.http
        ))
    {
        return Err(fail(
            MediaErrorCode::NativeFailure,
            MediaStage::HostPrepare,
            "serverinfo 内容与本次 host 配置不符",
        ));
    }
    Ok(())
}

/// 仅用于尽早报告冲突；最终 Ready 仍必须核对内核 PID 与 serverinfo。
pub(crate) fn preflight(endpoint: &LocalGameStreamEndpoint) -> MediaResult<()> {
    let mut tcp = Vec::new();
    let mut udp = Vec::new();
    let busy = |error| {
        let mut value = io(MediaStage::HostPrepare, "协商的 Sunshine 端口被占用", error);
        value.code = MediaErrorCode::PortInUse;
        value
    };
    for port in [
        endpoint.ports.http,
        endpoint.ports.https,
        endpoint.ports.rtsp,
        endpoint.base_port + 1,
    ] {
        tcp.push(std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, port)).map_err(busy)?);
    }
    for port in [
        endpoint.ports.video,
        endpoint.ports.control,
        endpoint.ports.audio,
    ] {
        udp.push(std::net::UdpSocket::bind((Ipv4Addr::LOCALHOST, port)).map_err(busy)?);
    }
    Ok(())
}

/// 上一个持有者退出后，内核回收其套接字的实测延迟为数十毫秒；超过此时长仍被占用即为真实冲突。
const RELEASE_WAIT: Duration = Duration::from_secs(2);

/// 有限等待协商端口可绑定；check 让等待保持可取消，超时仍返回 port_in_use。
pub(crate) fn wait_free(
    endpoint: &LocalGameStreamEndpoint,
    check: impl Fn() -> MediaResult<()>,
) -> MediaResult<()> {
    let deadline = Instant::now() + RELEASE_WAIT;
    loop {
        check()?;
        let result = preflight(endpoint);
        if result.is_ok() || Instant::now() >= deadline {
            return result;
        }
        std::thread::sleep(Duration::from_millis(25));
    }
}
