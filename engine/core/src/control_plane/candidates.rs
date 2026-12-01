// SPDX-License-Identifier: AGPL-3.0-only
use super::{lease_state::ServerClock, number, text, Profile, SessionGrant};
use crate::{Error, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use ed25519_dalek::SigningKey;
use serde_json::{json, Value};
use std::{
    net::{IpAddr, SocketAddr, UdpSocket},
    sync::atomic::{AtomicBool, Ordering},
    time::{Duration, Instant},
};
use zeroize::Zeroizing;

const PUNCH_ENDPOINT_BUDGET: Duration = Duration::from_millis(150);
const PUNCH_TOTAL_PROBE_BUDGET: Duration = Duration::from_millis(600);
const PUNCH_DNS_BUDGET: Duration = Duration::from_millis(250);
const PUNCH_TOTAL_GATHER_BUDGET: Duration = Duration::from_millis(1600);
const MAX_PUNCH_TICKET_BYTES: usize = 513;

struct PunchEndpoint {
    host: String,
    port: u16,
}

fn valid_endpoint_host(host: &str) -> bool {
    if host.is_empty()
        || host.len() > 253
        || host.chars().any(|c| c.is_control() || c.is_whitespace())
    {
        return false;
    }
    if let Ok(ip) = host.parse::<IpAddr>() {
        return !ip.is_unspecified() && !ip.is_multicast();
    }
    let dns = host.strip_suffix('.').unwrap_or(host);
    !dns.is_empty()
        && dns.split('.').all(|label| {
            !label.is_empty()
                && label.len() <= 63
                && label
                    .as_bytes()
                    .first()
                    .is_some_and(|byte| byte.is_ascii_alphanumeric())
                && label
                    .as_bytes()
                    .last()
                    .is_some_and(|byte| byte.is_ascii_alphanumeric())
                && label
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || byte == b'-')
        })
}

pub(super) struct PunchGrant {
    ticket: Zeroizing<String>,
    pub expires_at: u64,
    endpoints: Vec<PunchEndpoint>,
}

impl PunchGrant {
    pub(super) fn from_response(
        response: &mut Value,
        session: &Value,
        expected_session_id: &str,
        expected_device_id: &str,
        server_time_lower: u64,
        server_time_upper: u64,
    ) -> Result<Self> {
        let result = (|| {
            if text(response, "session_id")? != expected_session_id
                || text(response, "device_id")? != expected_device_id
            {
                return Err(Error::new(
                    "invalid_response",
                    "PunchGrant 会话或设备身份不匹配",
                ));
            }
            if response["relay_allowed"] != false {
                return Err(Error::new(
                    "invalid_response",
                    "PunchGrant 不得授权中继",
                ));
            }
            let expires_at = number(response, "expires_at")?;
            let session_expiry = number(session, "expires_at")?;
            let admission_expiry = number(&session["admission"], "expires_at")?;
            let coordination_expiry = super::material::coordination_expiry(session)?;
            if expires_at <= server_time_upper
                || expires_at > server_time_lower.saturating_add(30)
                || expires_at > session_expiry.min(admission_expiry).min(coordination_expiry)
            {
                return Err(Error::new(
                    "invalid_response",
                    "PunchGrant 期限超出当前准入或会话",
                ));
            }
            let endpoints = response["udp_endpoints"]
                .as_array()
                .ok_or_else(|| Error::new("invalid_response", "PunchGrant UDP端点无效"))?;
            if !(1..=4).contains(&endpoints.len()) {
                return Err(Error::new(
                    "invalid_response",
                    "PunchGrant UDP端点数量无效",
                ));
            }
            let mut parsed_endpoints = Vec::with_capacity(endpoints.len());
            for endpoint in endpoints {
                let host = text(endpoint, "host")?;
                if !valid_endpoint_host(host) {
                    return Err(Error::new(
                        "invalid_response",
                        "PunchGrant UDP地址无效",
                    ));
                }
                let port = u16::try_from(number(endpoint, "port")?)
                    .map_err(|_| Error::new("invalid_response", "PunchGrant UDP端口无效"))?;
                if port == 0 || endpoint["transport"] != "udp" {
                    return Err(Error::new(
                        "invalid_response",
                        "PunchGrant UDP端点无效",
                    ));
                }
                parsed_endpoints.push(PunchEndpoint {
                    host: host.to_owned(),
                    port,
                });
            }
            let ticket = text(response, "ticket")?;
            if !(32..=MAX_PUNCH_TICKET_BYTES).contains(&ticket.len()) {
                return Err(Error::new(
                    "invalid_response",
                    "PunchGrant 票据长度不适用于 STUN USERNAME",
                ));
            }
            Ok(Self {
                ticket: Zeroizing::new(ticket.to_owned()),
                expires_at,
                endpoints: parsed_endpoints,
            })
        })();
        super::wipe_json(response);
        result
    }
}

pub(super) fn punch_enabled(grant: SessionGrant, relay: bool, capabilities: &Value) -> bool {
    !relay && grant == SessionGrant::MediaSession && capabilities["features"]["punch"] == true
}

pub(super) fn new_probe_public_key() -> Result<String> {
    use rand_core::RngCore;
    let mut seed = Zeroizing::new([0_u8; 32]);
    rand_core::OsRng
        .try_fill_bytes(&mut *seed)
        .map_err(|_| Error::io())?;
    let signing_key = SigningKey::from_bytes(&*seed);
    Ok(URL_SAFE_NO_PAD.encode(signing_key.verifying_key().to_bytes()))
}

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

pub(super) fn append_ticketed_candidate(
    values: &mut Vec<Value>,
    socket: &UdpSocket,
    host: SocketAddr,
    grant: &PunchGrant,
    session_expiry: u64,
    clock: ServerClock,
    cancel: &AtomicBool,
    transport_cancel: &ornova::CancelHandle,
) -> Result<()> {
    if let Some(candidate) = ticketed_candidate(
        socket,
        host,
        grant,
        session_expiry,
        clock,
        cancel,
        transport_cancel,
    )? {
        values.push(candidate);
    }
    Ok(())
}

fn ticketed_candidate(
    socket: &UdpSocket,
    host: SocketAddr,
    grant: &PunchGrant,
    session_expiry: u64,
    clock: ServerClock,
    cancel: &AtomicBool,
    transport_cancel: &ornova::CancelHandle,
) -> Result<Option<Value>> {
    check_cancelled(cancel, transport_cancel)?;
    let ticket_deadline = clock.deadline(grant.expires_at)?;
    let session_deadline = clock.deadline(session_expiry)?;
    let hard_deadline = ticket_deadline.min(session_deadline);
    let gather_deadline = hard_deadline.min(Instant::now() + PUNCH_TOTAL_GATHER_BUDGET);
    let mut probe_remaining = PUNCH_TOTAL_PROBE_BUDGET;

    for endpoint in &grant.endpoints {
        check_cancelled(cancel, transport_cancel)?;
        if Instant::now() >= gather_deadline || probe_remaining.is_zero() {
            break;
        }
        let addresses = if let Ok(ip) = endpoint.host.parse::<IpAddr>() {
            vec![SocketAddr::new(ip, endpoint.port)]
        } else {
            match resolve_punch(
                &endpoint.host,
                endpoint.port,
                cancel,
                transport_cancel,
                gather_deadline,
            ) {
                Ok(addresses) => addresses,
                Err(error) => {
                    check_cancelled(cancel, transport_cancel)?;
                    if error.code == "cancelled" {
                        return Err(error);
                    }
                    continue;
                }
            }
        };
        let Some(server) = addresses.into_iter().find(|address| {
            address.is_ipv4() == host.is_ipv4()
                && !address.ip().is_unspecified()
                && !address.ip().is_multicast()
        }) else {
            continue;
        };
        let probe_budget = PUNCH_ENDPOINT_BUDGET
            .min(probe_remaining)
            .min(gather_deadline.saturating_duration_since(Instant::now()))
            .min(hard_deadline.saturating_duration_since(Instant::now()));
        if probe_budget.is_zero() {
            break;
        }
        let started = Instant::now();
        let mapped = ornova::stun::discover_cancellable_with_username(
            socket,
            server,
            grant.ticket.as_str(),
            probe_budget,
            transport_cancel,
        );
        probe_remaining = probe_remaining.saturating_sub(started.elapsed());
        let Ok(mapped) = mapped else {
            check_cancelled(cancel, transport_cancel)?;
            continue;
        };
        check_cancelled(cancel, transport_cancel)?;
        if mapped == host
            || mapped.is_ipv4() != host.is_ipv4()
            || mapped.port() == 0
            || mapped.ip().is_unspecified()
            || mapped.ip().is_multicast()
        {
            continue;
        }
        let expires_at = clock
            .lower()
            .saturating_add(55)
            .min(grant.expires_at)
            .min(session_expiry);
        if expires_at <= clock.upper() {
            return Ok(None);
        }
        return Ok(Some(json!({
            "kind":"srflx",
            "transport":"udp",
            "address":mapped.ip().to_string(),
            "port":mapped.port(),
            "expires_at":expires_at
        })));
    }
    check_cancelled(cancel, transport_cancel)?;
    Ok(None)
}

fn check_cancelled(cancel: &AtomicBool, transport_cancel: &ornova::CancelHandle) -> Result<()> {
    if cancel.load(Ordering::Acquire) || transport_cancel.is_cancelled() {
        Err(Error::new("cancelled", "候选发现已取消"))
    } else {
        Ok(())
    }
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

fn resolve_punch(
    host: &str,
    port: u16,
    cancel: &AtomicBool,
    transport_cancel: &ornova::CancelHandle,
    gather_deadline: Instant,
) -> Result<Vec<SocketAddr>> {
    let dns_deadline = (Instant::now() + PUNCH_DNS_BUDGET).min(gather_deadline);
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .map_err(|_| Error::io())?;
    let result = rt.block_on(async {
        let mut lookup = Box::pin(tokio::net::lookup_host((host, port)));
        loop {
            check_cancelled(cancel, transport_cancel)?;
            let remaining = dns_deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Ok(Vec::new());
            }
            match tokio::time::timeout(remaining.min(Duration::from_millis(25)), lookup.as_mut())
                .await
            {
                Ok(Ok(addresses)) => return Ok(addresses.take(8).collect()),
                Ok(Err(_)) => return Ok(Vec::new()),
                Err(_) => {}
            }
        }
    });
    rt.shutdown_timeout(Duration::from_millis(25));
    result
}

#[cfg(test)]
#[path = "candidates_tests.rs"]
mod tests;
