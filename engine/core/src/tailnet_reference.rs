// SPDX-License-Identifier: AGPL-3.0-only
use crate::{tunnel::Runtime, Error, Result};
use std::sync::{atomic::Ordering, Arc};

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
        let peer = snapshot
            .peers
            .into_iter()
            .find(|p| p.id == self.peer_id && p.online)
            .ok_or_else(|| Error::new("route_unavailable", "Tailnet对端已离线"))?;
        if !snapshot.logged_in || self.runtime.generation.load(Ordering::Acquire) != self.generation
        {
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
