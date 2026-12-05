// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    native::{Handle, Native},
    types::Request,
    Error,
};
use serde::Deserialize;
use std::{
    net::{Ipv4Addr, SocketAddr},
    sync::Arc,
};

#[derive(Deserialize)]
struct Reply {
    handle: u64,
    public_key: Option<String>,
    address: Option<String>,
    port: Option<u16>,
}
#[derive(Clone)]
pub struct AssistLink(Arc<Handle>);
impl AssistLink {
    pub(crate) fn key(native: Arc<Native>) -> Result<(Self, String), Error> {
        let result: Reply = native.call(&Request::new("assist_key", 0, 1000, 0))?;
        let link = Self(Arc::new(Handle {
            native,
            id: result.handle,
        }));
        Ok((
            link,
            result
                .public_key
                .ok_or_else(|| Error::local("invalid_response", "缺少临时传输公钥"))?,
        ))
    }
    pub(crate) fn listen(
        native: Arc<Native>,
        peer: &str,
        port: u16,
    ) -> Result<(Self, String, SocketAddr), Error> {
        let mut req = Request::new("assist_listen", 0, 15000, 0);
        req.peer_id = Some(peer);
        req.port = Some(port);
        let result: Reply = native.call(&req)?;
        let link = Self(Arc::new(Handle {
            native,
            id: result.handle,
        }));
        Ok((
            link,
            result
                .address
                .ok_or_else(|| Error::local("invalid_response", "缺少临时线路地址"))?,
            local_addr(result.port)?,
        ))
    }
    pub fn connect(&self, remote: &str, port: u16) -> Result<SocketAddr, Error> {
        let mut req = Request::new("assist_connect", self.0.id, 15000, 0);
        req.address = Some(remote);
        req.port = Some(port);
        let result: Reply = self.0.native.call(&req)?;
        local_addr(result.port)
    }
}
fn local_addr(port: Option<u16>) -> Result<SocketAddr, Error> {
    let port = port
        .filter(|p| *p != 0)
        .ok_or_else(|| Error::local("invalid_response", "缺少本地隧道端口"))?;
    Ok(SocketAddr::from((Ipv4Addr::LOCALHOST, port)))
}
