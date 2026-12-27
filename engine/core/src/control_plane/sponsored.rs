// SPDX-License-Identifier: AGPL-3.0-only
use super::{hex_bytes, lease_state::ServerClock, number, profile::Source, relay, text, Profile};
use crate::{Error, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use ed25519_dalek::{pkcs8::DecodePrivateKey, Signer, SigningKey};
use ornova::Identity;
use serde_json::{json, Value};
use std::{
    net::SocketAddr,
    sync::{atomic::AtomicBool, Arc},
};

pub(crate) struct Owner {
    provider: Arc<Profile>,
    id: String,
}
impl Owner {
    pub fn acquire(provider: Arc<Profile>, main: &Profile, session: &Value) -> Result<Self> {
        let permit = &session["route_permit"];
        if permit["claims"]["audience"] != provider.instance {
            return Err(Error::new("identity_changed", "授权的线路实例发生变化"));
        }
        let issued = provider.api(
            "POST",
            "/v0/sponsored_routes",
            Some(json!({"permit":permit})),
            None,
        )?;
        let id = text(&issued, "route_id")?.to_owned();
        hex_bytes::<16>(&id)?;
        let owner = Self { provider, id };
        let offer = json!({"route_id":owner.id,"origin":owner.provider.source.url,"fingerprint":owner.provider.source.fingerprint,"certificate_pem":owner.provider.source.certificate_pem});
        main.api(
            "PUT",
            &format!("/v0/sessions/{}/route", text(session, "session_id")?),
            Some(offer),
            None,
        )?;
        Ok(owner)
    }
    pub fn renew(&self, session: &Value, cancel: &AtomicBool) -> Result<()> {
        self.provider.api_cancel(
            "PUT",
            &format!("/v0/sponsored_routes/{}", self.id),
            Some(json!({"permit":session["route_permit"]})),
            None,
            cancel,
        )?;
        Ok(())
    }
}
impl Drop for Owner {
    fn drop(&mut self) {
        let p = self.provider.clone();
        let path = format!("/v0/sponsored_routes/{}", self.id);
        let _ = std::thread::Builder::new()
            .name("oreach-route-close".into())
            .spawn(move || {
                let _ = p.source.request(
                    "DELETE",
                    &path,
                    Some(&p.device_token),
                    None,
                    None,
                    &AtomicBool::new(false),
                    None,
                );
            });
    }
}
fn source(offer: &Value) -> Result<(Source, &str)> {
    let id = text(offer, "route_id")?;
    hex_bytes::<16>(id)?;
    let origin = text(offer, "origin")?;
    let canonical = crate::backend::target(origin, "/v0/capabilities")?
        .origin()
        .ascii_serialization();
    if canonical != origin {
        return Err(Error::invalid("线路地址不是规范的 HTTPS origin"));
    }
    Ok((
        Source {
            profile_id: String::new(),
            url: canonical,
            fingerprint: offer["fingerprint"].as_str().map(str::to_owned),
            certificate_pem: offer["certificate_pem"].as_str().map(str::to_owned),
        },
        id,
    ))
}
pub(super) fn stun(offer: &Value, cancel: &AtomicBool) -> Result<SocketAddr> {
    let (src, _) = source(offer)?;
    let config = src.request("GET", "/v0/relay/config", None, None, None, cancel, None)?;
    relay::credentials::configuration_server(&config)
}
pub(super) fn credentials(
    id: &Identity,
    session: &Value,
    clock: ServerClock,
    cancel: &AtomicBool,
) -> Result<ornova::transport::relay::TurnConfig> {
    let (src, route) = source(&session["route_offer"])?;
    let prefix = format!("/v0/sponsored_routes/{route}");
    let device = id.device_id();
    let challenge = src.request(
        "POST",
        &format!("{prefix}/challenge"),
        None,
        Some(json!({"device_id":device})),
        None,
        cancel,
        None,
    )?;
    let sid = text(session, "session_id")?;
    if challenge["route_id"] != route
        || challenge["session_id"] != sid
        || challenge["sponsor"] != session["initiator"]["device_id"]
        || challenge["guest"] != session["target"]["device_id"]
        || number(&challenge, "expires_at")? <= clock.upper()
    {
        return Err(Error::new("identity_changed", "线路挑战与会话设备不符"));
    }
    let nonce = text(&challenge, "nonce")?;
    super::decode::<32>(nonce)?;
    let msg = format!(
        "ornova/sponsored-turn/v1\0{}\0{route}\0{sid}\0{device}\0{nonce}",
        src.url
    );
    let der = zeroize::Zeroizing::new(id.to_pkcs8_der().map_err(|_| Error::io())?);
    let signing = SigningKey::from_pkcs8_der(&der).map_err(|_| Error::io())?;
    let proof = URL_SAFE_NO_PAD.encode(signing.sign(msg.as_bytes()).to_bytes());
    let mut reply = src.request(
        "POST",
        &format!("{prefix}/credentials"),
        None,
        Some(json!({"device_id":device,"nonce":nonce,"proof":proof})),
        None,
        cancel,
        None,
    )?;
    let config = reply["configuration"].take();
    relay::credentials::parse(
        reply["credentials"].take(),
        &config,
        session,
        &device,
        clock,
    )
}
