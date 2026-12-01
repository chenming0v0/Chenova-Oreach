// SPDX-License-Identifier: AGPL-3.0-only
//! 已批准控制面材料到标准传输的适配；调用方负责会话参与者和候选期限检查。
use crate::{Error, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use ornova::{
    invite::Candidate, CancelHandle, DeviceTransportIdentity, DirectListener, DirectSession,
    Identity, Invitation,
};
use serde_json::json;
use std::{
    collections::HashSet,
    net::{SocketAddr, UdpSocket},
    sync::Mutex,
    time::Duration,
};

pub struct ApprovedContext {
    pub grant: ornova::Grant,
    pub context_id: [u8; 16],
    pub admission_secret: [u8; 32],
    pub expires_at: u64,
    pub session_id: [u8; 16],
    pub responder_public_key: [u8; 32],
    pub responder_transport_identity: DeviceTransportIdentity,
    pub responder_candidates: Vec<Candidate>,
}
impl ApprovedContext {
    pub fn invitation(&self) -> Result<Invitation> {
        self.responder_transport_identity
            .peer_trust(self.responder_public_key)
            .map_err(oreach_mini_backend::failure)?;
        let metadata = &self.responder_transport_identity;
        let document = json!({
            "schema":"ornova.invite.v1", "mode":"direct", "transport_profile":metadata.profile,
            "auth_mode":"mtls", "context_id":URL_SAFE_NO_PAD.encode(self.context_id),
            "responder_device_id":ornova::identity::hex(&ornova::identity::device_id(&self.responder_public_key)),
            "ed25519_public_key":URL_SAFE_NO_PAD.encode(self.responder_public_key),
            "root_certificate_der":metadata.root_certificate_der,
            "root_certificate_sha256":metadata.root_certificate_sha256,
            "server_name":metadata.server_name, "admission_secret":URL_SAFE_NO_PAD.encode(self.admission_secret),
            "expires_at":self.expires_at, "candidates":self.responder_candidates, "granted_features":[self.grant.as_str()]
        });
        Invitation::from_json(&document.to_string())
            .map_err(oreach_mini_backend::failure)
            .map_err(Into::into)
    }
}
impl Drop for ApprovedContext {
    fn drop(&mut self) {
        use zeroize::Zeroize;
        self.admission_secret.zeroize();
    }
}

/// 每个控制面会话持有一个实例。已启动 context 不得因 HTTP 重取而重新发行。
/// 进程重启必须关闭旧控制面会话并申请新 context。
#[derive(Default)]
pub struct ContextRegistry(Mutex<HashSet<[u8; 16]>>);
impl ContextRegistry {
    pub fn claim(&self, context_id: [u8; 16]) -> Result<()> {
        let mut used = self.0.lock().map_err(|_| Error::io())?;
        if used.len() >= 4096 {
            return Err(Error::new("unavailable", "协调上下文容量已满，请重新登录"));
        }
        if !used.insert(context_id) {
            return Err(Error::new(
                "invitation_used",
                "此协调上下文已启动，必须申请新上下文",
            ));
        }
        Ok(())
    }
    pub fn listener(
        &self,
        identity: Identity,
        socket: UdpSocket,
        approved: &ApprovedContext,
        initiator_key: [u8; 32],
        initiator_transport: &DeviceTransportIdentity,
        initiator_candidates: Vec<SocketAddr>,
    ) -> Result<DirectListener> {
        self.listener_with_profile(
            identity,
            socket,
            approved,
            initiator_key,
            initiator_transport,
            initiator_candidates,
            ornova::MediaControlProfile::Legacy,
        )
    }
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn listener_with_profile(
        &self,
        identity: Identity,
        socket: UdpSocket,
        approved: &ApprovedContext,
        initiator_key: [u8; 32],
        initiator_transport: &DeviceTransportIdentity,
        initiator_candidates: Vec<SocketAddr>,
        profile: ornova::MediaControlProfile,
    ) -> Result<DirectListener> {
        let invite = approved.invitation()?;
        let peer = initiator_transport
            .peer_trust(initiator_key)
            .map_err(oreach_mini_backend::failure)?;
        let mut listener =
            DirectListener::from_socket_trusted_profile(identity, socket, invite, peer, profile)
                .map_err(oreach_mini_backend::failure)?;
        listener
            .set_punch_candidates(initiator_candidates)
            .map_err(oreach_mini_backend::failure)?;
        self.claim(approved.context_id)?;
        Ok(listener)
    }
}
pub fn connect(
    identity: Identity,
    socket: UdpSocket,
    approved: &ApprovedContext,
    expected_peer: [u8; 32],
    timeout: Duration,
    cancel: CancelHandle,
) -> Result<DirectSession> {
    connect_with_profile(
        identity,
        socket,
        approved,
        expected_peer,
        timeout,
        cancel,
        ornova::MediaControlProfile::Legacy,
    )
}
pub(crate) fn connect_with_profile(
    identity: Identity,
    socket: UdpSocket,
    approved: &ApprovedContext,
    expected_peer: [u8; 32],
    timeout: Duration,
    cancel: CancelHandle,
    profile: ornova::MediaControlProfile,
) -> Result<DirectSession> {
    let invite = approved.invitation()?;
    let family = socket.local_addr().map_err(|_| Error::io())?.is_ipv4();
    let candidates = approved
        .responder_candidates
        .iter()
        .map(Candidate::address)
        .filter(|c| c.is_ipv4() == family)
        .take(4)
        .collect();
    DirectSession::connect_candidates_with_grant_profile_cancellable(
        identity,
        invite,
        socket,
        candidates,
        approved.session_id,
        timeout,
        Some(expected_peer),
        cancel,
        approved.grant,
        profile,
    )
    .map_err(oreach_mini_backend::failure)
    .map_err(Into::into)
}
