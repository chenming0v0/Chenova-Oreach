// SPDX-License-Identifier: AGPL-3.0-only
use super::{number, text, Profile};
use crate::{Error, Result};
use oreach_tunnel::{AssistLink, TunnelEngine};
use serde_json::{json, Value};
use std::{
    net::SocketAddr,
    sync::atomic::AtomicBool,
    time::{Duration, Instant},
};

pub(crate) enum Endpoint {
    Host(TunnelEngine),
    Client(AssistLink),
}
impl Endpoint {
    pub(super) fn open(
        &self,
        p: &Profile,
        id: &str,
        session: &Value,
        port: u16,
        cancel: &AtomicBool,
    ) -> Result<(AssistLink, SocketAddr)> {
        let map = |e: oreach_tunnel::Error| Error::new(&e.code, &e.message);
        let path = format!("/v0/sessions/{id}");
        match self {
            Self::Host(engine) => {
                let (link, address, local) = engine
                    .assist_listen(text(session, "route_client_key")?, port)
                    .map_err(map)?;
                p.api_cancel(
                    "PUT",
                    &format!("{path}/route"),
                    Some(json!({"address":address})),
                    None,
                    cancel,
                )?;
                Ok((link, local))
            }
            Self::Client(link) => {
                let end = Instant::now() + Duration::from_secs(25);
                loop {
                    let mut value = p.api_cancel("GET", &path, None, None, cancel)?;
                    if value["session_id"] != id
                        || value["state"] != "accepted"
                        || value["initiator"] != session["initiator"]
                        || value["target"] != session["target"]
                        || value["route_client_key"] != session["route_client_key"]
                        || number(&value, "expires_at")? <= super::now()?
                    {
                        return Err(Error::new("authorization_denied", "临时 TS 会话授权已变化"));
                    }
                    if let Some(address) = value["route_offer"]["address"].as_str() {
                        let local = link.connect(address, port).map_err(map);
                        super::wipe_json(&mut value);
                        return Ok((link.clone(), local?));
                    }
                    if Instant::now() >= end {
                        return Err(Error::timeout());
                    }
                    std::thread::sleep(Duration::from_millis(600));
                }
            }
        }
    }
}
