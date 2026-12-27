// SPDX-License-Identifier: AGPL-3.0-only
use crate::*;

fn bad(stage: MediaStage, detail: &str) -> MediaError {
    MediaError {
        code: MediaErrorCode::InvalidInput,
        stage,
        detail: detail.into(),
        retryable: false,
        upstream_code: None,
    }
}
fn bounded(value: &str, max: usize) -> bool {
    !value.is_empty() && value.chars().count() <= max && !value.contains('\0')
}
impl MediaContext {
    pub fn validate_for(&self, lease: &SessionLease) -> MediaResult<()> {
        lease.validate()?;
        let descriptor = lease.descriptor();
        if self.session_id != descriptor.id || self.generation != descriptor.generation {
            return Err(MediaError {
                code: MediaErrorCode::StaleGeneration,
                stage: MediaStage::Authorization,
                detail: "媒体上下文不属于当前认证租约".into(),
                retryable: false,
                upstream_code: None,
            });
        }
        Ok(())
    }
}
impl AttemptKey {
    pub fn validate(&self) -> MediaResult<()> {
        if !bounded(&self.attempt_id, 128) {
            return Err(bad(MediaStage::Pairing, "配对attempt_id无效"));
        }
        Ok(())
    }
}
impl PairPrepare {
    pub fn validate(&self) -> MediaResult<()> {
        if !bounded(&self.client_unique_id, 128)
            || !bounded(&self.client_name, 128)
            || self.client_certificate.is_empty()
            || self.client_certificate.len() > 16384
        {
            return Err(bad(MediaStage::Pairing, "配对客户端标识无效"));
        }
        Ok(())
    }
}
impl PairingMessage {
    pub fn validate_for(
        &self,
        lease: &SessionLease,
        context: &MediaContext,
        attempt_id: &str,
    ) -> MediaResult<()> {
        context.validate_for(lease)?;
        if self.session_id != context.session_id
            || self.generation != context.generation
            || self.media_id != context.wire_media_id
            || self.attempt_id != attempt_id
        {
            return Err(MediaError {
                code: MediaErrorCode::StaleGeneration,
                stage: MediaStage::Pairing,
                detail: "配对消息不属于当前会话或attempt".into(),
                retryable: false,
                upstream_code: None,
            });
        }
        if !bounded(&self.attempt_id, 128) {
            return Err(bad(MediaStage::Pairing, "配对attempt_id无效"));
        }
        match &self.payload {
            PairingPayload::Prepare { request } => request.validate(),
            PairingPayload::Armed { server_certificate }
                if server_certificate.is_empty() || server_certificate.len() > 16384 =>
            {
                Err(bad(MediaStage::Pairing, "主机证书长度无效"))
            }
            PairingPayload::Completed { success, error } if *success == error.is_some() => {
                Err(bad(MediaStage::Pairing, "配对完成结果与错误字段不一致"))
            }
            _ => Ok(()),
        }
    }
}
impl HostOptions {
    pub fn validate(&self) -> MediaResult<()> {
        if self.display_id.is_empty() || self.display_id.contains('\0') {
            return Err(bad(MediaStage::HostPrepare, "显示器标识无效"));
        }
        Ok(())
    }
}
impl EventsRequest {
    pub fn validate(&self) -> MediaResult<()> {
        if self.max == 0 || self.max > MAX_EVENTS {
            return Err(bad(MediaStage::Request, "事件批次必须为1..=64"));
        }
        Ok(())
    }
}
impl TcpRouteHeader {
    pub fn validate_for(&self, context: &MediaContext) -> MediaResult<()> {
        if self.channel.is_datagram()
            || self.media_id != context.wire_media_id
            || self.generation != context.generation
        {
            return Err(bad(MediaStage::Route, "TCP路由通道或会话世代不匹配"));
        }
        Ok(())
    }
}
impl ClientStartRequest {
    pub fn validate_for(&self, lease: &SessionLease) -> MediaResult<()> {
        lease.validate()?;
        self.offer.validate_for(lease.descriptor())?;
        self.options.validate()?;
        if self.session_id != self.offer.session_id || self.generation != self.offer.generation {
            return Err(bad(MediaStage::Authorization, "启动请求与offer租约不一致"));
        }
        let supported = self.offer.codecs.iter().any(|cap| {
            cap.codec == self.options.codec
                && cap.bit_depths.contains(&self.options.bit_depth)
                && (!self.options.hdr || cap.hdr)
                && self.options.width <= cap.max_width
                && self.options.height <= cap.max_height
                && self.options.fps <= cap.max_fps
        });
        if !supported
            || (self.options.audio != AudioMode::Muted
                && !self.offer.audio.modes.contains(&self.options.audio))
        {
            return Err(MediaError {
                code: MediaErrorCode::Unsupported,
                stage: MediaStage::Negotiation,
                detail: "流配置超出host实际能力".into(),
                retryable: false,
                upstream_code: None,
            });
        }
        // Surface归属和本机decoder能力由registry/client后端检查。
        Ok(())
    }
}
impl RouteOpenRequest {
    pub fn validate_for(&self, lease: &SessionLease) -> MediaResult<()> {
        self.context.validate_for(lease)?;
        self.offer.validate_for(lease.descriptor())?;
        self.local_endpoint.validate()?;
        if self.local_endpoint.base_port != self.offer.base_port
            || self.context.wire_media_id != self.offer.media_id
        {
            return Err(bad(
                MediaStage::Route,
                "路由必须使用offer的同base端口与共享媒体ID",
            ));
        }
        Ok(())
    }
}

impl HostPrepare {
    pub fn validate(&self) -> MediaResult<()> {
        self.context.validate_for(&self.lease)?;
        self.endpoint.validate()?;
        self.options.validate()
    }
}
impl ClientStart {
    pub fn validate(&self) -> MediaResult<()> {
        self.context.validate_for(&self.lease)?;
        self.route.validate()?;
        let route = self.route.descriptor();
        if route.context != self.context || route.endpoint.base_port != self.offer.base_port {
            return Err(bad(MediaStage::Route, "client会话与route绑定不一致"));
        }
        ClientStartRequest {
            schema_version: SchemaVersion,
            session_id: self.context.session_id.clone(),
            generation: self.context.generation,
            offer: self.offer.clone(),
            surface_id: self.surface_id,
            options: self.options.clone(),
        }
        .validate_for(&self.lease)?;
        if self.context.wire_media_id != self.offer.media_id {
            return Err(bad(MediaStage::Route, "client会话与offer共享媒体ID不一致"));
        }
        Ok(())
    }
}
