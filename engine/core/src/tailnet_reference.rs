// SPDX-License-Identifier: AGPL-3.0-only
use crate::{tunnel::Runtime, Error, Result};
use oreach_tunnel::{Peer, Snapshot};
use std::{
    net::IpAddr,
    sync::{atomic::Ordering, Arc},
};

/// 只在当前 netmap 内解析唯一的远端节点。名称和同账号标记均不能绑定 Ornova 身份。
pub(crate) fn remote_peer<'a>(snapshot: &'a Snapshot, peer_id: &str) -> Result<&'a Peer> {
    if !snapshot.logged_in {
        return Err(Error::new("unauthorized", "Tailscale 尚未登录"));
    }
    let local = snapshot
        .self_node
        .as_ref()
        .filter(|node| !node.id.is_empty() && !snapshot.local_addresses.is_empty())
        .ok_or_else(|| Error::new("route_unavailable", "本机 Tailnet 身份尚未就绪"))?;
    if peer_id == local.id {
        return Err(Error::new("self_target", "不能远控本机"));
    }
    let mut matches = snapshot.peers.iter().filter(|peer| peer.id == peer_id);
    let peer = matches
        .next()
        .filter(|peer| !peer.id.is_empty() && peer.online && !peer.addresses.is_empty())
        .ok_or_else(|| Error::new("route_unavailable", "目标不是在线 Tailnet 节点"))?;
    if matches.next().is_some() {
        return Err(Error::new("identity_changed", "Tailnet 节点身份不唯一"));
    }
    let parse = |address: &str| {
        address
            .parse::<IpAddr>()
            .map(|ip| ip.to_canonical())
            .map_err(|_| Error::new("route_unavailable", "Tailnet 节点地址无效"))
    };
    for address in &peer.addresses {
        let ip = parse(address)?;
        for local in &snapshot.local_addresses {
            if parse(local)? == ip {
                return Err(Error::new("self_target", "不能远控本机"));
            }
        }
    }
    Ok(peer)
}

/// 可信Tailnet身份引用；只提供真实runtime/Node/peer，不包含媒体授权或SessionLease。
#[derive(Clone)]
pub struct TailnetPeerRef {
    runtime: Arc<Runtime>,
    generation: u64,
    peer_id: String,
}
pub struct TailnetPeerSnapshot {
    pub runtime: oreach_tunnel::TunnelEngine,
    pub node: oreach_tunnel::Node,
    pub peer: oreach_tunnel::Peer,
    pub local_addresses: Vec<String>,
}
impl TailnetPeerRef {
    pub fn snapshot(&self) -> Result<TailnetPeerSnapshot> {
        self.runtime.check()?;
        if self.runtime.generation.load(Ordering::Acquire) != self.generation {
            return Err(Error::new("route_unavailable", "Tailnet身份代次已变化"));
        }
        let snapshot = self.runtime.snapshot()?;
        let peer = remote_peer(&snapshot, &self.peer_id)?.clone();
        if self.runtime.generation.load(Ordering::Acquire) != self.generation {
            return Err(Error::new("route_unavailable", "Tailnet身份已退出"));
        }
        self.runtime.check()?;
        Ok(TailnetPeerSnapshot {
            runtime: self.runtime.engine.clone(),
            node: self.runtime.node.clone(),
            peer,
            local_addresses: snapshot.local_addresses,
        })
    }
}
impl crate::Engine {
    /// 调用方须保留引用并在消费前重新snapshot；此方法不执行媒体批准。
    pub fn tailscale_peer(&self, peer_id: &str) -> Result<TailnetPeerRef> {
        if self.closed.load(Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        let runtime = self.tunnel.runtime()?;
        let reference = TailnetPeerRef {
            generation: runtime.generation.load(Ordering::Acquire),
            runtime,
            peer_id: peer_id.into(),
        };
        reference.snapshot()?;
        Ok(reference)
    }
}
