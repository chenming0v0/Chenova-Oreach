// SPDX-License-Identifier: AGPL-3.0-only
//! 同账号节点的只读身份交换。仅关联列表和排除本机，不产生会话、授权或可用线路。
use super::{
    identity::Identity,
    protocol::{random_id, valid_id, Message, DEFAULT_PORT},
    service::{lock, Service},
    wire::{self, Channel, Reader},
};
use crate::{
    control_plane::{decode, ControlPlane},
    tailnet_reference::remote_peer,
    tunnel::Runtime,
    Error, Result,
};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use ed25519_dalek::{pkcs8::DecodePrivateKey, Signature, Signer, SigningKey, VerifyingKey};
use oreach_tunnel::{Peer, Snapshot};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{
    collections::{HashMap, HashSet},
    net::{IpAddr, SocketAddr},
    sync::{atomic::Ordering, Arc, Mutex, Weak},
    time::{Duration, Instant},
};

const READ_TIMEOUT: Duration = Duration::from_secs(3);
const DIAL_TIMEOUT_MS: u32 = 4000;
const LIFETIME: Duration = Duration::from_secs(300);
const OFFLINE_GRACE: Duration = Duration::from_secs(30);

fn retry_delay(attempts: u32) -> Duration {
    let secs = match attempts {
        0 | 1 => 5,
        2 => 15,
        3 => 30,
        _ => 60,
    };
    Duration::from_secs(secs)
}

pub(crate) struct Bindings {
    device: ornova::Identity,
    control: Weak<ControlPlane>,
    cache: Mutex<Cache>,
}

#[derive(Clone, PartialEq, Eq)]
struct Scope {
    generation: u64,
    node: String,
    addresses: Vec<String>,
    profiles: Vec<String>,
}

#[derive(Default)]
struct Cache {
    scope: Option<Scope>,
    entries: HashMap<String, Entry>,
}

struct Entry {
    addresses: Vec<String>,
    device: Option<String>,
    expires: Instant,
    retry: Instant,
    attempts: u32,
    online: bool,
}

impl Entry {
    fn new(peer: &Peer, now: Instant) -> Self {
        Self {
            addresses: peer.addresses.clone(),
            device: None,
            expires: now,
            retry: now,
            attempts: 0,
            online: peer.online,
        }
    }

    fn confirmed(&mut self, id: String, now: Instant) {
        self.device = Some(id);
        self.expires = now + LIFETIME;
        self.retry = self.expires - Duration::from_secs(60);
        self.attempts = 0;
    }
}

impl Cache {
    fn select(&mut self, scope: &Scope) {
        if self.scope.as_ref() != Some(scope) {
            self.entries.clear();
            self.scope = Some(scope.clone());
        }
    }

    // 每次快照最多启动两个后台查询。新节点首次失败后尽快重试，旧端退避。
    fn project(
        &mut self,
        scope: &Scope,
        state: &Snapshot,
        value: &mut Value,
        now: Instant,
    ) -> Vec<String> {
        self.select(scope);
        let mut requests = Vec::new();
        let mut seen = HashSet::new();
        let duplicates: HashSet<_> = state
            .peers
            .iter()
            .filter_map(|p| (!seen.insert(&p.id)).then_some(&p.id))
            .collect();
        self.entries.retain(|id, _| seen.contains(id));
        for (index, peer) in state.peers.iter().enumerate() {
            if peer.id == scope.node
                || peer.id.is_empty()
                || !peer.same_account
                || peer.addresses.is_empty()
                || duplicates.contains(&peer.id)
            {
                self.entries.remove(&peer.id);
                continue;
            }
            let entry = self
                .entries
                .entry(peer.id.clone())
                .or_insert_with(|| Entry::new(peer, now));
            if entry.addresses != peer.addresses {
                *entry = Entry::new(peer, now);
            }
            if entry.online != peer.online {
                entry.online = peer.online;
                entry.expires = entry.expires.min(now + OFFLINE_GRACE);
                entry.retry = now;
                entry.attempts = 0;
            }
            if now >= entry.expires {
                entry.device = None;
            }
            if let (Some(id), Some(row)) = (
                &entry.device,
                value.get_mut("peers").and_then(|rows| rows.get_mut(index)),
            ) {
                row["ornova_device_id"] = Value::String(id.clone());
            }
            if peer.online && now >= entry.retry && requests.len() < 2 {
                entry.attempts = entry.attempts.saturating_add(1);
                entry.retry = now + retry_delay(entry.attempts);
                requests.push(peer.id.clone());
            }
        }
        requests
    }

    fn reset_backoff(&mut self, now: Instant) {
        for entry in self.entries.values_mut() {
            if entry.device.is_none() {
                entry.retry = now;
            }
        }
    }
}

impl crate::Engine {
    // TS 可能先于账号登记完成；使用同一查询队列预热，不阻塞登记或改变登录结果。
    pub(crate) fn refresh_tailnet_bindings(&self) {
        let Ok(runtime) = self.tunnel.runtime() else {
            return;
        };
        let service = self.tailnet_media.clone();
        let _ = self.tailnet_media.spawn(move || {
            let generation = runtime.generation.load(Ordering::Acquire);
            if let Ok(state) = runtime.snapshot() {
                runtime
                    .bindings
                    .project(&runtime, generation, &service, &state, &mut Value::Null);
            }
        });
    }
}

impl Bindings {
    pub(crate) fn new(owner: &crate::Engine) -> Self {
        Self {
            device: owner.identity.clone(),
            control: Arc::downgrade(&owner.control),
            cache: Mutex::default(),
        }
    }

    pub(crate) fn clear(&self) {
        *lock(&self.cache) = Cache::default();
    }

    pub(crate) fn reset_backoff(&self) {
        lock(&self.cache).reset_backoff(Instant::now());
    }

    fn scope(&self, state: &Snapshot, generation: u64) -> Option<Scope> {
        let local = state.self_node.as_ref()?;
        if !state.logged_in || local.id.is_empty() || state.local_addresses.is_empty() {
            return None;
        }
        let mut profiles: Vec<_> = self
            .control
            .upgrade()?
            .all()
            .into_iter()
            .filter(|p| p.check().is_ok())
            .map(|p| p.epoch.clone())
            .collect();
        profiles.sort_unstable();
        (!profiles.is_empty()).then(|| Scope {
            generation,
            node: local.id.clone(),
            addresses: state.local_addresses.clone(),
            profiles,
        })
    }

    pub(crate) fn project(
        &self,
        runtime: &Arc<Runtime>,
        generation: u64,
        service: &Arc<Service>,
        state: &Snapshot,
        value: &mut Value,
    ) {
        if runtime.generation.load(Ordering::Acquire) != generation || runtime.check().is_err() {
            return;
        }
        let Some(scope) = self.scope(state, generation) else {
            if state.logged_in
                || state.login_required
                || matches!(
                    state.backend_state.as_str(),
                    "NeedsLogin" | "NeedsMachineAuth"
                )
            {
                self.clear();
            }
            return;
        };
        let requests = lock(&self.cache).project(&scope, state, value, Instant::now());
        for peer in requests {
            let runtime = runtime.clone();
            let scope = scope.clone();
            let worker = service.clone();
            let _ = service.spawn(move || {
                let _ = query(&runtime, &worker, &scope, &peer);
            });
        }
    }

    pub(crate) fn require_remote(
        &self,
        state: &Snapshot,
        peer: &Peer,
        generation: u64,
    ) -> Result<()> {
        let cache = lock(&self.cache);
        let Some(entry) = cache.entries.get(&peer.id) else {
            return Ok(());
        };
        if peer.same_account
            && entry.addresses == peer.addresses
            && entry.expires > Instant::now()
            && entry
                .device
                .as_ref()
                .is_some_and(|id| *id == self.device.device_id())
            && cache.scope == self.scope(state, generation)
        {
            return Err(Error::new("self_target", "不能远控本机"));
        }
        Ok(())
    }

    fn remember(&self, identity: &Identity, scope: &Scope, device_id: String) -> Result<()> {
        let state = identity.runtime.snapshot()?;
        identity.check_snapshot(&state)?;
        if self.scope(&state, identity.generation).as_ref() != Some(scope) {
            return Err(changed());
        }
        let peer = remote_peer(&state, &identity.peer_id)?;
        let mut cache = lock(&self.cache);
        cache.select(scope);
        let now = Instant::now();
        let mut entry = Entry::new(peer, now);
        entry.confirmed(device_id, now);
        cache.entries.insert(peer.id.clone(), entry);
        Ok(())
    }
}

fn changed() -> Error {
    Error::new("identity_changed", "Tailnet 设备身份未能核实")
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Proof {
    public_key: String,
    signature: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Response {
    challenge: String,
    proof: Proof,
}

// 双方都根据真实连接源和当前 netmap 重建节点 ID。仅随机挑战来自对端。
fn transcript(signer: &str, verifier: &str, challenge: &str) -> Result<Vec<u8>> {
    if !valid_id(challenge) || signer.is_empty() || verifier.is_empty() || signer == verifier {
        return Err(changed());
    }
    serde_json::to_vec(&("oreach/tailnet/device/v1", signer, verifier, challenge))
        .map_err(|_| changed())
}

impl Proof {
    fn create(device: &ornova::Identity, local: &str, peer: &str, challenge: &str) -> Result<Self> {
        let input = transcript(local, peer, challenge)?;
        // Ornova 的 DER 返回值与 dalek 的短期 SigningKey 均在释放时清零。
        let der = device.to_pkcs8_der().map_err(|_| Error::io())?;
        let key = SigningKey::from_pkcs8_der(&der).map_err(|_| Error::io())?;
        Ok(Self {
            public_key: URL_SAFE_NO_PAD.encode(device.public_key()),
            signature: URL_SAFE_NO_PAD.encode(key.sign(&input).to_bytes()),
        })
    }

    fn verify(&self, peer: &str, local: &str, challenge: &str) -> Result<String> {
        let key = decode::<32>(&self.public_key)?;
        let signature = Signature::from_bytes(&decode::<64>(&self.signature)?);
        VerifyingKey::from_bytes(&key)
            .map_err(|_| changed())?
            .verify_strict(&transcript(peer, local, challenge)?, &signature)
            .map_err(|_| changed())?;
        Ok(ornova::identity::hex(&ornova::identity::device_id(&key)))
    }
}

fn connection(
    runtime: &Arc<Runtime>,
    generation: u64,
    channel: &Channel,
    reader: &Reader,
) -> Result<(Identity, Scope)> {
    let local = channel.socket()?.local_address;
    let identity = Identity::from_source(
        runtime.clone(),
        generation,
        &local,
        reader.source.ok_or_else(changed)?,
    )?;
    identity.require_same_account()?;
    let state = runtime.snapshot()?;
    identity.check_snapshot(&state)?;
    let scope = runtime
        .bindings
        .scope(&state, generation)
        .ok_or_else(changed)?;
    Ok((identity, scope))
}

pub(super) fn respond(
    runtime: &Arc<Runtime>,
    generation: u64,
    channel: &Channel,
    reader: &mut Reader,
    challenge: &str,
) -> Result<()> {
    let bound: SocketAddr = channel
        .socket()?
        .local_address
        .parse()
        .map_err(|_| changed())?;
    if bound.port() != DEFAULT_PORT || !valid_id(challenge) {
        return Err(changed());
    }
    let (identity, scope) = connection(runtime, generation, channel, reader)?;
    let peer = &identity.peer_id;
    let nonce = random_id()?;
    channel.send(&Response {
        challenge: nonce.clone(),
        proof: Proof::create(&runtime.bindings.device, &scope.node, peer, challenge)?,
    })?;
    let answer: Proof = reader.receive(READ_TIMEOUT)?;
    runtime
        .bindings
        .remember(&identity, &scope, answer.verify(peer, &scope.node, &nonce)?)
}

fn query(runtime: &Arc<Runtime>, service: &Service, scope: &Scope, peer: &str) -> Result<()> {
    let state = runtime.snapshot()?;
    let generation = runtime.generation.load(Ordering::Acquire);
    let target = remote_peer(&state, peer)?;
    if !target.same_account || runtime.bindings.scope(&state, generation).as_ref() != Some(scope) {
        return Err(changed());
    }
    let address = target
        .addresses
        .iter()
        .find(|ip| ip.parse::<IpAddr>().is_ok_and(|ip| ip.is_ipv4()))
        .or(target.addresses.first())
        .ok_or_else(changed)?;
    let channel = service.channel(runtime)?;
    let socket = runtime
        .node
        .dial(
            "tcp",
            peer,
            Some(address),
            DEFAULT_PORT,
            DIAL_TIMEOUT_MS,
            Some(channel.token()),
        )
        .map_err(wire::error)?;
    channel.install(socket)?;
    let mut reader = Reader::new(channel.clone());
    let nonce = random_id()?;
    channel.send(&Message::IdentifyDeviceV1 {
        challenge: nonce.clone(),
    })?;
    let response: Response = reader.receive(READ_TIMEOUT)?;
    let (identity, current) = connection(runtime, generation, &channel, &reader)?;
    if identity.peer_id != peer || &current != scope {
        return Err(changed());
    }
    let id = response.proof.verify(peer, &scope.node, &nonce)?;
    channel.send(&Proof::create(
        &runtime.bindings.device,
        &scope.node,
        peer,
        &response.challenge,
    )?)?;
    runtime.bindings.remember(&identity, scope, id)
}

#[cfg(test)]
#[path = "bindings_tests.rs"]
mod tests;
