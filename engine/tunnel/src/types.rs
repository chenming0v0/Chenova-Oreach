// SPDX-License-Identifier: AGPL-3.0-only
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Serialize)]
pub struct Config {
    pub state_dir: String,
    pub hostname: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub control_url: Option<String>,
}
#[derive(Clone, Deserialize, Serialize)]
pub struct Snapshot {
    pub logged_in: bool,
    #[serde(default)]
    pub login_required: bool,
    pub display_name: String,
    pub login_url: String,
    pub backend_state: String,
    pub local_addresses: Vec<String>,
    pub peers: Vec<Peer>,
    #[serde(default, rename = "self", skip_serializing_if = "Option::is_none")]
    pub self_node: Option<LocalNode>,
}
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct LocalNode {
    pub id: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub os: String,
}
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Peer {
    pub id: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub os: String,
    pub addresses: Vec<String>,
    pub online: bool,
    #[serde(default)]
    pub same_account: bool,
    #[serde(flatten)]
    pub measurement: Measurement,
}
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Measurement {
    pub path: String,
    pub rtt_ms: Option<f64>,
    pub measured_at: Option<i64>,
    pub measurement_state: String,
    #[serde(default)]
    pub derp_region: Option<String>,
    #[serde(default)]
    pub target_ip: Option<String>,
}
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Error {
    pub code: String,
    pub message: String,
    #[serde(default)]
    pub transferred: usize,
}
impl Error {
    pub(crate) fn local(code: &str, message: &str) -> Self {
        Self {
            code: code.into(),
            message: message.into(),
            transferred: 0,
        }
    }
}
impl std::fmt::Display for Error {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.message)
    }
}
impl std::error::Error for Error {}

#[derive(Debug, Deserialize)]
pub struct UdpStatistics {
    pub receive_buffer_bytes: u64,
    pub receive_dropped: u64,
}

#[derive(Debug, Deserialize)]
pub struct ReadResult {
    pub count: usize,
    pub from: String,
}
#[derive(Deserialize)]
pub(crate) struct HandleResult {
    pub handle: u64,
    #[serde(default)]
    pub local_address: String,
}

#[derive(Serialize)]
pub(crate) struct Request<'a> {
    pub op: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub address: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub network_state: Option<&'a crate::NetworkState>,
    pub handle: u64,
    pub timeout_ms: u32,
    pub cancel_id: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub config: Option<&'a Config>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub auth_key: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub hostname: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub peer_id: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ip: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub network: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub port: Option<u16>,
}
impl<'a> Request<'a> {
    pub fn new(op: &'a str, handle: u64, timeout_ms: u32, cancel_id: u64) -> Self {
        Self {
            network_state: None,
            address: None,
            op,
            handle,
            timeout_ms,
            cancel_id,
            config: None,
            auth_key: None,
            hostname: None,
            peer_id: None,
            ip: None,
            network: None,
            port: None,
        }
    }
}

impl std::fmt::Debug for Snapshot {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Snapshot")
            .field("logged_in", &self.logged_in)
            .field("backend_state", &self.backend_state)
            .finish_non_exhaustive()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn peer_os_round_trips_and_defaults_when_absent() {
        let with_os = serde_json::json!({
            "id": "peer-1",
            "name": "oreach-windows-mofo",
            "os": "windows",
            "addresses": ["100.64.0.2"],
            "online": true,
            "same_account": true,
            "path": "direct",
            "rtt_ms": 12.5,
            "measured_at": 1700000000,
            "measurement_state": "fresh"
        });
        let peer: Peer = serde_json::from_value(with_os).unwrap();
        assert_eq!(peer.os, "windows");
        let encoded = serde_json::to_value(&peer).unwrap();
        assert_eq!(encoded["os"], "windows");

        let without_os = serde_json::json!({
            "id": "peer-2",
            "name": "oreach-legacy-mofo",
            "addresses": ["100.64.0.3"],
            "online": false,
            "path": "unknown",
            "rtt_ms": null,
            "measured_at": null,
            "measurement_state": "unmeasured"
        });
        let legacy: Peer = serde_json::from_value(without_os).unwrap();
        assert_eq!(legacy.os, "");
        let encoded_legacy = serde_json::to_value(&legacy).unwrap();
        assert!(encoded_legacy.get("os").is_none());
    }
}
