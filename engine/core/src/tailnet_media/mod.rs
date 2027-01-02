// SPDX-License-Identifier: AGPL-3.0-only
//! Tailnet媒体批准；身份来自原生netmap及实际连接源，JSON不能构造授权。
pub(crate) mod bindings;
mod bootstrap;
pub(crate) mod control;
mod handshake;
mod identity;
pub(crate) mod protocol;
pub(crate) mod service;
pub(crate) mod session;
pub(crate) mod wire;
use crate::{Error, Result};
pub use bootstrap::STREAM_PORT;
use oreach_media_api::{Cancellation, MediaRole, SessionLease};
pub use protocol::DEFAULT_PORT;
use serde::Deserialize;
use serde_json::Value;
use std::sync::Arc;

/// 平台保留此owner直至route shutdown、manager停止和平台资源释放全部完成。
/// 不实现Deserialize/Clone；领取一次，控制流读者始终归manager。
pub struct TailnetMediaOwner {
    session: Arc<session::Session>,
    lease: Arc<SessionLease>,
}
impl TailnetMediaOwner {
    pub fn lease(&self) -> Arc<SessionLease> {
        self.lease.clone()
    }
    pub fn media_control_profile(&self) -> oreach_media_api::StreamControlProfile {
        self.session.profile
    }
    pub fn role(&self) -> MediaRole {
        self.session.role
    }
    pub fn route_id(&self) -> &str {
        &self.session.route_id
    }
    pub fn validate(&self) -> Result<()> {
        self.session.refresh_identity()?;
        self.lease.validate().map_err(crate::media::request_error)
    }
    /// 实际Node和固定两端地址；数据通道仍由标准tsnet UDP/TCP承载。
    pub fn binding(&self) -> Result<oreach_media_transport::TailnetBinding> {
        self.validate()?;
        let identity = &self.session.identity;
        Ok(oreach_media_transport::TailnetBinding {
            runtime: identity.runtime.engine.clone(),
            node: identity.runtime.node.clone(),
            peer_id: identity.peer_id.clone(),
            peer_ip: identity.peer_ip,
            local_ip: identity.local_ip,
            max_datagram_size: self.session.context.max_datagram_size,
            video: self.session.video_counters(),
        })
    }
    pub fn cancel(&self) {
        self.session.cancel();
    }
    pub fn snapshot(&self) -> Value {
        self.session.view()
    }
}
impl Drop for TailnetMediaOwner {
    fn drop(&mut self) {
        self.cancel();
    }
}
#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
enum Input {
    Listen {
        port: Option<u16>,
        #[serde(default)]
        same_account_only: bool,
        #[serde(default)]
        identity_only: bool,
    },
    Sessions,
    Get {
        session_id: String,
    },
    Accept {
        session_id: String,
        expected_revision: u64,
        expected_peer_id: String,
        expected_grant: String,
        user_confirmed: bool,
    },
    JoinSameAccount {
        session_id: String,
        expected_revision: u64,
        expected_peer_id: String,
    },
    Reject {
        session_id: String,
        expected_revision: u64,
        expected_peer_id: String,
    },
    Cancel {
        session_id: String,
    },
    Stop,
}
impl crate::Engine {
    pub(crate) fn tailnet_media_request(&self, payload: &str) -> Result<Value> {
        let input: Input = crate::parse(payload)?;
        match input {
            Input::Listen {
                port,
                same_account_only,
                identity_only,
            } => {
                let manager = if identity_only {
                    None
                } else {
                    Some(self.media_manager()?)
                };
                self.tailnet_media.listen(
                    self.tunnel.runtime()?,
                    port.unwrap_or(DEFAULT_PORT),
                    manager,
                    same_account_only,
                    identity_only,
                )
            }
            Input::Sessions => Ok(self.tailnet_media.list()),
            Input::Get { session_id } => Ok(self.tailnet_media.get(&session_id)?.view()),
            Input::Accept {
                session_id,
                expected_revision,
                expected_peer_id,
                expected_grant,
                user_confirmed,
            } => {
                if !user_confirmed || expected_grant != "media_session" {
                    return Err(Error::new("permission_denied", "必须明确同意媒体用途"));
                }
                self.tailnet_decide(
                    &session_id,
                    expected_revision,
                    &expected_peer_id,
                    true,
                    false,
                )
            }
            Input::JoinSameAccount {
                session_id,
                expected_revision,
                expected_peer_id,
            } => self.tailnet_decide(
                &session_id,
                expected_revision,
                &expected_peer_id,
                true,
                true,
            ),
            Input::Reject {
                session_id,
                expected_revision,
                expected_peer_id,
            } => self.tailnet_decide(
                &session_id,
                expected_revision,
                &expected_peer_id,
                false,
                false,
            ),
            Input::Cancel { session_id } => {
                let entry = self.tailnet_media.get(&session_id)?;
                entry.cancel();
                Ok(entry.view())
            }
            Input::Stop => {
                self.tailnet_media.stop(false)?;
                Ok(serde_json::json!({"source":"tailscale","stopped":true}))
            }
        }
    }
    fn tailnet_decide(
        &self,
        id: &str,
        revision: u64,
        peer: &str,
        accept: bool,
        same_account_only: bool,
    ) -> Result<Value> {
        let entry = self.tailnet_media.get(id)?;
        let session = entry
            .session
            .lock()
            .unwrap()
            .clone()
            .ok_or_else(|| Error::new("invalid_state", "申请尚未进入审批"))?;
        if same_account_only {
            session.identity.require_same_account()?;
        }
        session.refresh_identity()?;
        session.decide(revision, peer, accept)?;
        Ok(session.view())
    }
    /// 只认本Engine当前已批准TS route；普通JSON不能提供lease或原生对象。
    pub fn take_tailnet_media(&self, route_id: &str) -> Result<TailnetMediaOwner> {
        if self.closed.load(std::sync::atomic::Ordering::Acquire) {
            return Err(Error::unavailable());
        }
        self.tailnet_media.take(route_id)
    }
}
