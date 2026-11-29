// SPDX-License-Identifier: AGPL-3.0-only
use super::{number, text, Profile};
use crate::{Error, Result};
use serde_json::{json, Value};
use std::{
    net::{SocketAddr, UdpSocket},
    sync::atomic::{AtomicBool, Ordering},
    time::Duration,
};

pub(super) fn gather(
    p: &Profile,
    socket: &UdpSocket,
    host: SocketAddr,
    expires: u64,
    time: u64,
    cancel: &AtomicBool,
) -> Result<Vec<Value>> {
    let ttl = (time + 55).min(expires);
    let candidate = |kind: &str, a: SocketAddr| json!({"kind":kind,"transport":"udp","address":a.ip().to_string(),"port":a.port(),"expires_at":ttl});
    let mut values = vec![candidate("host", host)];
    if let Some(endpoints) = p.capabilities["stun_endpoints"].as_array() {
        for endpoint in endpoints.iter().take(4) {
            if cancel.load(Ordering::Acquire) {
                return Err(Error::new("cancelled", "候选发现已取消"));
            }
            let name = text(endpoint, "host")?;
            let port = u16::try_from(number(endpoint, "port")?)
                .map_err(|_| Error::invalid("STUN端口无效"))?;
            if port == 0 || endpoint["transport"] != "udp" {
                return Err(Error::invalid("STUN端点无效"));
            }
            let resolved = if let Ok(ip) = name.parse() {
                vec![SocketAddr::new(ip, port)]
            } else {
                resolve(name, port, cancel)?
            };
            if let Some(server) = resolved.into_iter().find(|a| a.is_ipv4() == host.is_ipv4()) {
                // 首次Endpoint接管前使用同一个socket；每端点等待150ms，可及时取消。
                if let Ok(mapped) =
                    ornova::stun::discover(socket, server, Duration::from_millis(150))
                {
                    if mapped != host {
                        values.push(candidate("srflx", mapped));
                    }
                }
            }
        }
    }
    Ok(values)
}
fn resolve(host: &str, port: u16, cancel: &AtomicBool) -> Result<Vec<SocketAddr>> {
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .map_err(|_| Error::io())?;
    let result = rt.block_on(async {
        let mut lookup = Box::pin(tokio::net::lookup_host((host, port)));
        for _ in 0..10 {
            if cancel.load(Ordering::Acquire) {
                return Err(Error::new("cancelled", "候选DNS查询已取消"));
            }
            match tokio::time::timeout(Duration::from_millis(25), lookup.as_mut()).await {
                Ok(Ok(v)) => return Ok(v.take(8).collect()),
                Ok(Err(_)) => return Ok(Vec::new()),
                Err(_) => {}
            }
        }
        Ok(Vec::new())
    });
    rt.shutdown_timeout(Duration::from_millis(25));
    result
}
