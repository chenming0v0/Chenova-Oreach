// SPDX-License-Identifier: AGPL-3.0-or-later
//! 握手与心跳的丢包/环路回归测试。

use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::Duration;

use async_trait::async_trait;
use mofo_session::{fingerprint_hex, ClientSession, HostSession, HANDSHAKE_TIMEOUT};
use mofo_tunnel::{PacketIo, TokioPacketIo, TunnelError};
use ornova::codec::Packet;
use ornova::crypto::IdentityKey;
use ornova::types::MsgType;

/// 丢弃第一个发往对端的 KX_CONFIRM，模拟 UDP 单包丢失。
struct DropFirstKxConfirm {
    inner: TokioPacketIo,
    dropped: AtomicBool,
}

#[async_trait]
impl PacketIo for DropFirstKxConfirm {
    fn local_addr(&self) -> Result<SocketAddr, TunnelError> {
        self.inner.local_addr()
    }

    async fn send_to(&self, buf: &[u8], addr: SocketAddr) -> Result<usize, TunnelError> {
        if let Ok(packet) = Packet::from_bytes(buf) {
            if packet.header.msg_type == MsgType::KxConfirm
                && !self.dropped.swap(true, Ordering::SeqCst)
            {
                return Ok(buf.len());
            }
        }
        self.inner.send_to(buf, addr).await
    }

    async fn recv_from(&self, buf: &mut [u8]) -> Result<(usize, SocketAddr), TunnelError> {
        self.inner.recv_from(buf).await
    }
}

/// 统计发送次数的包装，用于确认心跳没有双向风暴。
struct CountingIo {
    inner: TokioPacketIo,
    sends: Arc<AtomicUsize>,
}

#[async_trait]
impl PacketIo for CountingIo {
    fn local_addr(&self) -> Result<SocketAddr, TunnelError> {
        self.inner.local_addr()
    }

    async fn send_to(&self, buf: &[u8], addr: SocketAddr) -> Result<usize, TunnelError> {
        self.sends.fetch_add(1, Ordering::SeqCst);
        self.inner.send_to(buf, addr).await
    }

    async fn recv_from(&self, buf: &mut [u8]) -> Result<(usize, SocketAddr), TunnelError> {
        self.inner.recv_from(buf).await
    }
}

async fn bind_io() -> (TokioPacketIo, SocketAddr) {
    let io = TokioPacketIo::bind("127.0.0.1:0".parse().unwrap())
        .await
        .unwrap();
    let addr = io.local_addr().unwrap();
    (io, addr)
}

#[tokio::test]
async fn kx_confirm_loss_recovers_via_retransmit() {
    let (host_io, host_addr) = bind_io().await;
    let host_wrapper = Arc::new(DropFirstKxConfirm {
        inner: host_io,
        dropped: AtomicBool::new(false),
    });
    let host_identity = Arc::new(IdentityKey::generate());
    let host_fingerprint = fingerprint_hex(&host_identity.fingerprint());
    let host = HostSession::start(host_wrapper, Arc::clone(&host_identity)).unwrap();

    let (client_io, _) = bind_io().await;
    let client = tokio::time::timeout(
        Duration::from_secs(15),
        ClientSession::connect(
            Arc::new(client_io),
            host_addr,
            Arc::new(IdentityKey::generate()),
            Some(&host_fingerprint),
            HANDSHAKE_TIMEOUT,
        ),
    )
    .await
    .expect("握手不应超时")
    .expect("KX_CONFIRM 丢失后应通过重传恢复");
    assert_eq!(client.peer_fingerprint(), host_fingerprint);
    host.stop();
}

#[tokio::test]
async fn heartbeat_reply_is_one_way() {
    let (host_io, host_addr) = bind_io().await;
    let host_identity = Arc::new(IdentityKey::generate());
    let host_fingerprint = fingerprint_hex(&host_identity.fingerprint());
    let host = HostSession::start(Arc::new(host_io), Arc::clone(&host_identity)).unwrap();

    let (client_io, _) = bind_io().await;
    let sends = Arc::new(AtomicUsize::new(0));
    let counting = Arc::new(CountingIo {
        inner: client_io,
        sends: Arc::clone(&sends),
    });
    let mut client = ClientSession::connect(
        counting,
        host_addr,
        Arc::new(IdentityKey::generate()),
        Some(&host_fingerprint),
        HANDSHAKE_TIMEOUT,
    )
    .await
    .unwrap();

    let baseline = sends.load(Ordering::SeqCst);
    client.send_heartbeat().await.unwrap();
    let _ = client.recv(Duration::from_millis(600)).await;
    let after = sends.load(Ordering::SeqCst);
    assert_eq!(
        after,
        baseline + 1,
        "客户端只应发送一次心跳，不应回应被控端的心跳"
    );
    host.stop();
}
