// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    control_plane::{self, Profile},
    Error, Result,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    sync::{Arc, Mutex, Weak},
    time::Instant,
};
use zeroize::Zeroizing;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Input {
    target_device_id: String,
    #[serde(default)]
    sources: Vec<RouteSource>,
    #[serde(default)]
    include_tailscale: bool,
    tailscale_port: Option<u16>,
    tailscale_network: Option<String>,
    invite: Option<String>,
    expected_peer_public_key: Option<String>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RouteSource {
    profile_id: String,
    url: String,
    fingerprint: Option<String>,
    certificate_pem: Option<String>,
    token: Option<String>,
}
#[derive(Clone)]
pub(crate) enum Kind {
    Control {
        profile: Weak<Profile>,
        epoch: String,
        key: [u8; 32],
    },
    Invitation {
        invite: Zeroizing<String>,
        key: [u8; 32],
    },
    Tailscale {
        runtime: Weak<crate::tunnel::Runtime>,
        epoch: String,
        generation: u64,
        peer: String,
        network: String,
        port: u16,
    },
}
#[derive(Clone)]
pub(crate) struct Route {
    pub target: String,
    pub expires_at: u64,
    pub kind: Kind,
    pub public: Value,
}
#[derive(Default)]
pub(crate) struct Routes(Mutex<HashMap<String, Route>>);
impl Routes {
    fn insert(
        &self,
        target: &str,
        expires_at: u64,
        kind: Kind,
        mut public: Value,
    ) -> Result<Value> {
        let id = control_plane::random_id()?;
        public["route_id"] = json!(id);
        public["target_device_id"] = json!(target);
        public["expires_at"] = json!(expires_at);
        public["available"] = json!(true);
        let mut map = self.0.lock().map_err(|_| Error::io())?;
        map.retain(|_, r| r.expires_at > control_plane::millis());
        if map.len() >= 128 {
            return Err(Error::new(
                "unavailable",
                "线路选择缓存已满，请等待旧选择到期",
            ));
        }
        map.insert(
            id.clone(),
            Route {
                target: target.into(),
                expires_at,
                kind,
                public: public.clone(),
            },
        );
        Ok(public)
    }
    pub fn resolve(&self, id: &str, target: &str) -> Result<Route> {
        let r = self
            .0
            .lock()
            .map_err(|_| Error::io())?
            .get(id)
            .cloned()
            .ok_or_else(|| Error::new("route_unavailable", "线路选择不存在"))?;
        if r.target != target {
            return Err(Error::new("route_unavailable", "线路与目标不匹配"));
        }
        if r.expires_at <= control_plane::millis() {
            return Err(Error::new("route_expired", "线路选择已到期，请刷新"));
        }
        match &r.kind {
            Kind::Control { profile, epoch, .. } => {
                let p = profile
                    .upgrade()
                    .ok_or_else(|| Error::new("route_unavailable", "线路账号已退出"))?;
                p.check()
                    .map_err(|_| Error::new("route_unavailable", "线路账号已失效"))?;
                if &p.epoch != epoch {
                    return Err(Error::new("route_unavailable", "设备凭据已更新"));
                }
            }
            Kind::Tailscale {
                runtime,
                epoch,
                generation,
                ..
            } => {
                let r = runtime
                    .upgrade()
                    .ok_or_else(|| Error::new("route_unavailable", "隧道已退出"))?;
                r.check()?;
                if &r.epoch != epoch
                    || r.generation.load(std::sync::atomic::Ordering::Acquire) != *generation
                {
                    return Err(Error::new("route_unavailable", "隧道身份已更新"));
                }
            }
            Kind::Invitation { .. } => {}
        }
        Ok(r)
    }
    pub fn discover(
        &self,
        input: Input,
        control: &control_plane::ControlPlane,
        tunnel: &crate::tunnel::Tunnel,
    ) -> Result<Value> {
        if input.target_device_id.is_empty()
            || input.target_device_id.len() > 128
            || input.sources.len() > 16
        {
            return Err(Error::invalid("目标或来源数量无效"));
        }
        let mut routes = Vec::new();
        for mut source in input.sources {
            let result = (|| {
                let p = control.get(&source.profile_id)?;
                let supplied = source.token.take().map(Zeroizing::new);
                if supplied
                    .as_ref()
                    .is_some_and(|t| t.as_str() != p.account_token.as_str())
                {
                    return Err(Error::new("unauthorized", "线路凭据不属于已登记账号"));
                }
                let origin = crate::backend::target(&source.url, "/v0")?
                    .origin()
                    .ascii_serialization();
                if origin != p.source.url
                    || source.fingerprint != p.source.fingerprint
                    || source.certificate_pem != p.source.certificate_pem
                {
                    return Err(Error::new("route_unavailable", "来源与已登记配置不匹配"));
                }
                control_plane::hex_bytes::<32>(&input.target_device_id)?;
                let start = Instant::now();
                let account = p.source.request(
                    "GET",
                    "/v0/account",
                    Some(&p.account_token),
                    None,
                    None,
                    &p.cancel,
                    None,
                )?;
                if account["account_id"] != p.account["account_id"] {
                    p.stop();
                    return Err(Error::new("unauthorized", "线路账号身份变化"));
                }
                let device = p.api(
                    "GET",
                    &format!("/v0/devices/{}", input.target_device_id),
                    None,
                    None,
                )?;
                if device["device_id"] != input.target_device_id
                    || device["online"] != true
                    || device["accepting_sessions"] != true
                    || control_plane::number(&device, "lease_expires_at")? <= control_plane::now()?
                {
                    return Err(Error::new("device_offline", "目标未在线等待连接"));
                }
                let key = control_plane::decode::<32>(control_plane::text(
                    &device["identity_key"],
                    "public_key",
                )?)?;
                if ornova::identity::hex(&ornova::identity::device_id(&key))
                    != input.target_device_id
                {
                    return Err(Error::new("identity_changed", "目标公钥与设备ID不匹配"));
                }
                let expires = (control_plane::millis() + 30000)
                    .min(p.expires_at * 1000)
                    .min(control_plane::number(&device, "lease_expires_at")? * 1000);
                self.insert(&input.target_device_id,expires,Kind::Control{profile:Arc::downgrade(&p),epoch:p.epoch.clone(),key},json!({"profile_id":source.profile_id,"source":p.source_kind,"name":p.source.url,"path":"direct-quic","grant":"diagnostic_echo","latency":{"target":"server","target_id":p.source.url,"measurement_state":"success","rtt_ms":start.elapsed().as_secs_f64()*1000.0,"measured_at":control_plane::millis()}}))
            })();
            routes.push(match result {Ok(v)=>v,Err(e)=>json!({"profile_id":source.profile_id,"source":"self_hosted","path":"direct-quic","available":false,"reason_code":e.code})});
        }
        if let Some(invite) = input.invite {
            let parsed =
                ornova::Invitation::from_uri(&invite).map_err(oreach_mini_backend::failure)?;
            let key = crate::parse_peer(input.expected_peer_public_key.as_deref())?
                .unwrap_or(parsed.public_key());
            if key != parsed.public_key()
                || ornova::identity::hex(&ornova::identity::device_id(&key))
                    != input.target_device_id
            {
                return Err(Error::new("identity_changed", "邀请与目标身份不匹配"));
            }
            routes.push(self.insert(&input.target_device_id,(control_plane::millis()+30000).min(parsed.expires_at()*1000),Kind::Invitation{invite:Zeroizing::new(invite),key},json!({"source":"direct","name":"局域网 / 邀请直连","path":"direct-quic","grant":"diagnostic_echo"}))?);
        }
        if input.include_tailscale {
            let result = (|| {
                let r = tunnel.runtime()?;
                let generation = r.generation.load(std::sync::atomic::Ordering::Acquire);
                let snapshot = r.snapshot()?;
                if r.generation.load(std::sync::atomic::Ordering::Acquire) != generation {
                    return Err(Error::new("route_unavailable", "隧道身份已退出"));
                }
                if !snapshot.logged_in {
                    return Err(Error::new("unauthorized", "Tailscale尚未登录"));
                }
                let peer = snapshot
                    .peers
                    .iter()
                    .find(|p| p.id == input.target_device_id && p.online)
                    .ok_or_else(|| Error::new("route_unavailable", "目标不是在线Tailnet peer"))?;
                let port = input
                    .tailscale_port
                    .filter(|p| *p > 0)
                    .ok_or_else(|| Error::invalid("TS线路需要目标媒体传输端口"))?;
                let network = input.tailscale_network.as_deref().unwrap_or("udp");
                if !["tcp", "udp"].contains(&network) {
                    return Err(Error::invalid("TS网络须为tcp或udp"));
                }
                self.insert(&input.target_device_id,control_plane::millis()+30000,Kind::Tailscale{runtime:Arc::downgrade(&r),epoch:r.epoch.clone(),generation,peer:peer.id.clone(),network:network.into(),port},json!({"source":"tailscale","name":peer.name,"path":peer.measurement.path,"grant":"transport_socket","latency":{"target":"device","target_id":peer.id,"measurement_state":peer.measurement.measurement_state,"rtt_ms":peer.measurement.rtt_ms,"measured_at":peer.measurement.measured_at}}))
            })();
            routes.push(match result {
                Ok(v) => v,
                Err(e) => json!({"source":"tailscale","available":false,"reason_code":e.code}),
            });
        }
        Ok(
            json!({"target_device_id":input.target_device_id,"generated_at":control_plane::millis(),"routes":routes}),
        )
    }
}

impl crate::Engine {
    pub(crate) fn connect_selected(&self, input: crate::ConnectInput) -> Result<Value> {
        if input.verification_code.is_some() {
            return Err(Error::new("unsupported", "当前仅支持明确批准的诊断授权"));
        }
        let expected = crate::parse_peer(input.expected_peer_public_key.as_deref())?;
        if let Some(id) = input.route_id {
            if input.invite.is_some() {
                return Err(Error::invalid("选择route_id时不得同时提供另一份邀请"));
            }
            let target = input
                .target_device_id
                .ok_or_else(|| Error::invalid("选择线路需要目标设备ID"))?;
            let route = self.routes.resolve(&id, &target)?;
            match route.kind {
                Kind::Control { profile, key, .. } => {
                    if expected.is_some_and(|pin| pin != key) {
                        return Err(Error::new("identity_changed", "线路公钥与已配对身份不一致"));
                    }
                    let p = profile
                        .upgrade()
                        .ok_or_else(|| Error::new("route_unavailable", "线路账号已退出"))?;
                    self.start_control(
                        crate::control_plane::transport::Selection {
                            profile: p,
                            target_device_id: target,
                            expected_key: key,
                            route_id: id,
                            session_id: None,
                            bind_addr: input.bind_addr.unwrap_or_else(crate::default_bind),
                            advertise_addr: input.advertise_addr,
                        },
                        true,
                    )
                }
                Kind::Invitation { invite, key } => {
                    if expected.is_some_and(|pin| pin != key) {
                        return Err(Error::new("identity_changed", "线路公钥与已配对身份不一致"));
                    }
                    let mut value = self.connect_invite(invite.to_string(), Some(key))?;
                    let _worker = self.active()?;
                    if self.status() != value {
                        return Err(Error::new("cancelled", "连接已取消"));
                    }
                    value["route_id"] = json!(id);
                    value["source"] = json!("direct");
                    value["path"] = json!("direct-quic");
                    crate::session::publish(&self.snapshot, value.clone());
                    Ok(value)
                }
                Kind::Tailscale {
                    runtime,
                    generation,
                    peer,
                    network,
                    port,
                    ..
                } => {
                    if expected.is_some() {
                        return Err(Error::invalid(
                            "TS peer使用Tailnet身份，不接受Ornova公钥替代",
                        ));
                    }
                    let runtime = runtime
                        .upgrade()
                        .ok_or_else(|| Error::new("route_unavailable", "隧道已退出"))?;
                    let epoch = {
                        let mut worker = self.active()?;
                        Self::stop(&mut worker)?;
                        self.clear_tunnel_socket();
                        self.connection_epoch
                            .fetch_add(1, std::sync::atomic::Ordering::AcqRel)
                            + 1
                    };
                    let state = runtime.snapshot()?;
                    if !state.logged_in || !state.peers.iter().any(|p| p.id == peer && p.online) {
                        return Err(Error::new("route_unavailable", "Tailnet身份或目标已失效"));
                    }
                    let socket = runtime.dial(&peer, &network, port, generation)?;
                    let _worker = self.active()?;
                    if self
                        .connection_epoch
                        .load(std::sync::atomic::Ordering::Acquire)
                        != epoch
                    {
                        let _ = socket.close();
                        return Err(Error::new("cancelled", "TS拨号已取消"));
                    }
                    let value = json!({"status":"transport_ready","route_id":id,"source":"tailscale","path":route.public["path"],"peer_id":peer,"transport":"tailscale","media_ready":false});
                    *self.tunnel_socket.lock().map_err(|_| Error::io())? = Some((id, socket));
                    crate::session::publish(&self.snapshot, value.clone());
                    Ok(value)
                }
            }
        } else {
            let invite = input
                .invite
                .ok_or_else(|| Error::invalid("connect需要invite或route_id"))?;
            if let Some(target) = input.target_device_id {
                let parsed =
                    ornova::Invitation::from_uri(&invite).map_err(oreach_mini_backend::failure)?;
                if ornova::identity::hex(&ornova::identity::device_id(&parsed.public_key()))
                    != target
                {
                    return Err(Error::new("identity_changed", "邀请与目标设备不一致"));
                }
            }
            self.connect_invite(invite, expected)
        }
    }
}
