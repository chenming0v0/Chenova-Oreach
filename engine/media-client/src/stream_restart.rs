// SPDX-License-Identifier: AGPL-3.0-only
use crate::{ffi, MoonlightClient};
use oreach_media_api::*;
use std::sync::{Arc, Weak};

/// 仅由成功启动写入；弱引用不延长原批准、路由或回调 owner 的生命周期。
pub(crate) struct RestartState {
    context: MediaContext,
    lease: Weak<SessionLease>,
    route: Weak<RouteLease>,
    surface: SurfaceId,
    offer: MediaOffer,
    options: StreamOptions,
    app: Application,
    pub identity: String,
    revision: StreamRevision,
    requests: Vec<StreamRequestId>,
    operation: OperationId,
    cancellation: Weak<dyn Cancellation>,
    events: Weak<dyn BackendEvents>,
}

impl RestartState {
    pub fn initial(
        request: &ClientStart,
        operation: &OperationContext,
        identity: String,
        app: Application,
    ) -> Self {
        Self {
            context: request.context.clone(),
            lease: Arc::downgrade(&request.lease),
            route: Arc::downgrade(&request.route),
            surface: request.surface_id,
            offer: request.offer.clone(),
            options: request.options.clone(),
            app,
            identity,
            revision: StreamRevision::MIN,
            requests: Vec::new(),
            operation: operation.operation_id,
            cancellation: Arc::downgrade(&operation.cancellation),
            events: Arc::downgrade(&operation.events),
        }
    }

    pub fn validate(
        &self,
        request: &ClientStart,
        key: &StreamKey,
        operation: &OperationContext,
    ) -> MediaResult<()> {
        if key.context != request.context
            || request.context != self.context
            || !Weak::ptr_eq(&self.lease, &Arc::downgrade(&request.lease))
            || !Weak::ptr_eq(&self.route, &Arc::downgrade(&request.route))
            || request.surface_id != self.surface
        {
            return Err(ffi::failure(
                MediaErrorCode::StaleGeneration,
                MediaStage::Negotiation,
                "重启必须属于原会话、批准、路由和Surface",
            ));
        }
        if request
            .route
            .descriptor()
            .max_datagram_size
            .is_some_and(|size| {
                size < request.options.packet_size + STREAM_DATAGRAM_HEADER_BYTES as u32
            })
        {
            return Err(ffi::failure(
                MediaErrorCode::MtuUnsupported,
                MediaStage::Route,
                "route数据报容量不足以承载v2流封套",
            ));
        }
        if request.offer.server_certificate_sha256 != self.offer.server_certificate_sha256 {
            return Err(ffi::failure(
                MediaErrorCode::CertificateChanged,
                MediaStage::Pairing,
                "重启offer不能替换原批准的固定证书",
            ));
        }
        if request.offer != self.offer {
            return Err(ffi::failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Negotiation,
                "重启必须复用原可信offer",
            ));
        }
        if key.revision <= self.revision
            || key
                .request_id
                .as_ref()
                .is_none_or(|id| self.requests.contains(id))
        {
            return Err(ffi::failure(
                MediaErrorCode::StaleGeneration,
                MediaStage::Negotiation,
                "重启请求缺少新流代次或使用了旧请求标识",
            ));
        }
        if self.requests.len() >= STREAM_CHANGE_MAX_REQUESTS {
            return Err(ffi::failure(
                MediaErrorCode::InvalidState,
                MediaStage::Negotiation,
                "当前批准的流重启次数已达上限",
            ));
        }
        if self.operation == operation.operation_id
            || Weak::ptr_eq(&self.cancellation, &Arc::downgrade(&operation.cancellation))
            || Weak::ptr_eq(&self.events, &Arc::downgrade(&operation.events))
        {
            return Err(ffi::failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Negotiation,
                "重启需要新OperationContext、取消源和流事件包装",
            ));
        }
        let options = &request.options;
        if options.codec != self.options.codec
            || options.bit_depth != self.options.bit_depth
            || options.hdr != self.options.hdr
            || options.audio != self.options.audio
            || options.packet_size != self.options.packet_size
        {
            return Err(ffi::failure(
                MediaErrorCode::Unsupported,
                MediaStage::Negotiation,
                "重启不能改变codec、位深、HDR、音频或packet_size",
            ));
        }
        Ok(())
    }

    pub fn advance(&mut self, key: StreamKey, operation: &OperationContext) {
        self.revision = key.revision;
        if let Some(id) = key.request_id {
            self.requests.push(id);
        }
        self.operation = operation.operation_id;
        self.cancellation = Arc::downgrade(&operation.cancellation);
        self.events = Arc::downgrade(&operation.events);
    }

    pub fn validate_app(&self, app: &Application) -> MediaResult<()> {
        if app != &self.app {
            return Err(ffi::failure(
                MediaErrorCode::AppNotFound,
                MediaStage::AppList,
                "重启应用的真实ID或名称已改变",
            ));
        }
        Ok(())
    }
}

impl ClientStreamControl for MoonlightClient {
    fn supported(&self) -> bool {
        self.restart_supported()
    }

    fn restart(
        &self,
        request: ClientStart,
        key: StreamKey,
        operation: OperationContext,
    ) -> MediaFuture<'_, MediaSessionId> {
        if !self.restart_supported() {
            return Box::pin(async {
                Err(ffi::failure(
                    MediaErrorCode::Unsupported,
                    MediaStage::Negotiation,
                    "原生库不支持已有配对核验与流重启",
                ))
            });
        }
        self.start_session(request, operation, Some(key))
    }
}
