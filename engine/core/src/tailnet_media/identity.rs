// SPDX-License-Identifier: AGPL-3.0-only
use crate::{tunnel::Runtime, Error, Result};
use std::{
    net::{IpAddr, SocketAddr},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
};

/// 只能从原生连接的LocalAddr/RemoteAddr和此Node的netmap产生。
pub(crate) struct Identity {
    pub runtime: Arc<Runtime>,
    pub generation: u64,
    pub local_id: String,
    pub peer_id: String,
    pub peer_name: String,
    pub peer_ip: IpAddr,
    pub local_ip: IpAddr,
    same_account_only: AtomicBool,
}
impl Identity {
    pub(crate) fn from_source(
        runtime: Arc<Runtime>,
        generation: u64,
        local: &str,
        source: SocketAddr,
    ) -> Result<Self> {
        let local: SocketAddr = local
            .parse()
            .map_err(|_| Error::new("unauthorized", "无真实本机地址"))?;
        let snapshot = runtime.snapshot()?;
        let mut peers = snapshot.peers.iter().filter(|p| {
            p.online
                && p.addresses
                    .iter()
                    .any(|a| a.parse::<IpAddr>().ok() == Some(source.ip()))
        });
        let peer = peers
            .next()
            .ok_or_else(|| Error::new("unauthorized", "连接源不属于在线Tailnet peer"))?;
        if peer.id.is_empty() || peers.next().is_some() {
            return Err(Error::new("unauthorized", "Tailnet身份不唯一"));
        }
        let identity = Self {
            runtime,
            generation,
            local_id: snapshot
                .self_node
                .as_ref()
                .ok_or_else(Error::unavailable)?
                .id
                .clone(),
            peer_id: peer.id.clone(),
            peer_name: peer.name.clone(),
            peer_ip: source.ip(),
            local_ip: local.ip(),
            same_account_only: AtomicBool::new(false),
        };
        identity.check_snapshot(&snapshot)?;
        Ok(identity)
    }
    pub(crate) fn check_generation(&self) -> Result<()> {
        self.runtime.check()?;
        if self.runtime.generation.load(Ordering::Acquire) != self.generation {
            return Err(Error::new("identity_changed", "Tailnet登录代次变化"));
        }
        Ok(())
    }
    pub(super) fn check_snapshot(&self, s: &oreach_tunnel::Snapshot) -> Result<()> {
        self.check_generation()?;
        let peer = crate::tailnet_reference::remote_peer(s, &self.peer_id)
            .map_err(|_| Error::new("identity_changed", "已批准Tailnet节点或peer已失效"))?;
        self.runtime
            .bindings
            .require_remote(s, peer, self.generation)?;
        if !s.self_node.as_ref().is_some_and(|n| n.id == self.local_id)
            || !s
                .local_addresses
                .iter()
                .any(|a| a.parse::<IpAddr>().ok() == Some(self.local_ip))
            || !peer
                .addresses
                .iter()
                .any(|a| a.parse::<IpAddr>().ok() == Some(self.peer_ip))
        {
            return Err(Error::new(
                "identity_changed",
                "已批准Tailnet节点或peer已失效",
            ));
        }
        if self.same_account_only.load(Ordering::Acquire) && !peer.same_account {
            return Err(Error::new(
                "permission_denied",
                "此线路仅支持同一 Tailscale 账号的设备",
            ));
        }
        Ok(())
    }
    pub(crate) fn require_same_account(&self) -> Result<()> {
        self.same_account_only.store(true, Ordering::Release);
        self.refresh()
    }
    pub(crate) fn refresh(&self) -> Result<()> {
        self.check_snapshot(&self.runtime.snapshot()?)
    }
}
