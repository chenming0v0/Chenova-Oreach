// SPDX-License-Identifier: AGPL-3.0-only
use crate::stream_primitives::stream_contract_error;
use crate::*;

fn session_id(value: &str) -> MediaResult<()> {
    if value.is_empty() || value.len() > 128 {
        return Err(stream_contract_error("会话标识长度无效"));
    }
    Ok(())
}

impl StreamChangeRequestV2 {
    pub fn validate(&self) -> MediaResult<()> {
        session_id(&self.session_id)?;
        self.options.validate()
    }

    /// 只判断本批支持范围；双方设备能力仍由 manager 和 host 的真实准备结果决定。
    pub fn supported_options(&self, current: &StreamOptions) -> bool {
        (1..=8192).contains(&self.options.width)
            && (1..=8192).contains(&self.options.height)
            && [30, 60, 90, 120, 144].contains(&self.options.fps)
            && (2000..=500000).contains(&self.options.bitrate_kbps)
            && self.options.codec == VideoCodec::H264
            && self.options.bit_depth == 8
            && !self.options.hdr
            && self.options.codec == current.codec
            && self.options.bit_depth == current.bit_depth
            && self.options.hdr == current.hdr
            && self.options.audio == current.audio
            && self.options.packet_size == current.packet_size
    }
}

impl StreamStatusRequestV2 {
    pub fn validate(&self) -> MediaResult<()> {
        session_id(&self.session_id)
    }
}

impl StreamObservationsV2 {
    pub fn empty() -> Self {
        Self {
            host: None,
            decoder: None,
            first_presented: None,
            measured: None,
        }
    }

    /// 这里只验证回执内容；session/permit、真实 join 和最终 ACK 由 manager 验证。
    pub fn missing_for(&self, requested: &StreamOptions) -> Vec<MissingStreamEvidence> {
        let mut missing = Vec::new();
        if self
            .host
            .as_ref()
            .is_none_or(|host| !host.matches_requested(requested))
        {
            missing.push(MissingStreamEvidence::HostSessionParameters);
        }
        if self
            .decoder
            .as_ref()
            .is_none_or(|decoder| !decoder.matches_requested(requested))
        {
            missing.push(MissingStreamEvidence::DecoderOutputDimensions);
        }
        if !matches!((&self.decoder, &self.first_presented), (Some(decoder), Some(frame))
            if frame.sink_instance == decoder.sink_instance
                && frame.decoder_serial == decoder.decoder_serial
                && frame.frame_index == decoder.frame_index
                && frame.pts_us == decoder.pts_us
                && frame.monotonic_us > 0)
        {
            missing.push(MissingStreamEvidence::FirstNewFrame);
        }
        missing
    }
}

impl HostStreamReceiptV2 {
    pub fn matches_requested(&self, requested: &StreamOptions) -> bool {
        self.accepted.width == requested.width
            && self.accepted.height == requested.height
            && self.accepted.fps == requested.fps
            && self.rtsp_budget_kbps == requested.bitrate_kbps
            && self.rtsp_encoder_bitrate_kbps > 0
            && self.accepted.encoder_bitrate_bps == u64::from(self.rtsp_encoder_bitrate_kbps) * 1000
            && self.actual.width == Some(requested.width)
            && self.actual.height == Some(requested.height)
            && self.actual.encoder_bitrate_bps == Some(self.accepted.encoder_bitrate_bps)
            && matches!((self.actual.fps_num, self.actual.fps_den), (Some(n), Some(d))
                if d > 0 && u64::from(n) == u64::from(requested.fps) * u64::from(d))
            && !self.encoder.is_empty()
            && !self.backend.is_empty()
    }
}

impl DecoderOutputV2 {
    pub fn matches_requested(&self, requested: &StreamOptions) -> bool {
        self.visible_width == requested.width
            && self.visible_height == requested.height
            && self.coded_width >= self.visible_width
            && self.coded_height >= self.visible_height
            && self.coded_width <= 32767
            && self.coded_height <= 32767
            && !self.implementation.is_empty()
    }
}

impl StreamStatusV2 {
    /// 不接受由单独首帧、setup 入参或旧代次拼出的成功状态。
    pub fn validate(&self) -> MediaResult<()> {
        session_id(&self.session_id)?;
        if let Some(requested) = &self.requested {
            requested.validate()?;
        }
        if ![1, 2].contains(&self.capability.control_version)
            || ![1, 2].contains(&self.capability.route_epoch_version)
            || (self.capability.can_change_current
                && (self.capability.control_version != 2
                    || self.capability.route_epoch_version != 2
                    || self.capability.reason.is_some()))
        {
            return Err(stream_contract_error("能力来源与协商版本不一致"));
        }
        if let Some(to) = self.to_stream_revision {
            if self.from_stream_revision.is_none_or(|from| to <= from) {
                return Err(stream_contract_error("新流代次必须大于原流代次"));
            }
        }
        if self.outcome == StreamOutcomeV2::Idle
            || (self.outcome == StreamOutcomeV2::Stopped && self.request_id.is_none())
        {
            if self.request_id.is_some()
                || self.from_stream_revision.is_some()
                || self.to_stream_revision.is_some()
                || self.requested.is_some()
            {
                return Err(stream_contract_error("空闲状态不能携带切换请求"));
            }
        } else if self.request_id.is_none()
            || self.requested.is_none()
            || self.from_stream_revision.is_none()
        {
            return Err(stream_contract_error("交易状态缺少原请求身份或参数"));
        }
        if self.outcome == StreamOutcomeV2::Stopped
            && (self.current_stream_usable
                || self.remaining_ms.is_some()
                || !matches!(
                    (self.phase, self.cleanup_pending),
                    (StreamPhaseV2::Stopping, true) | (StreamPhaseV2::Closed, false)
                ))
        {
            return Err(stream_contract_error("停止状态必须保留真实回收阶段"));
        }
        if self.capability.can_change_current
            && (self.phase != StreamPhaseV2::Stable
                || !self.current_stream_usable
                || self.cleanup_pending)
        {
            return Err(stream_contract_error(
                "只有当前可用的稳定流可以声明切换能力",
            ));
        }
        if self.outcome == StreamOutcomeV2::Applied {
            let requested = self
                .requested
                .as_ref()
                .ok_or_else(|| stream_contract_error("成功状态缺少请求"))?;
            if self.phase != StreamPhaseV2::Stable
                || self.applied_revision != Some(self.stream_revision)
                || self.to_stream_revision != Some(self.stream_revision)
                || !self.current_stream_usable
                || self.cleanup_pending
                || self.remaining_ms.is_some()
                || self.error.is_some()
                || !self.missing_evidence.is_empty()
                || !self.observed.missing_for(requested).is_empty()
            {
                return Err(stream_contract_error(
                    "实际参数、输出尺寸与同帧呈现证据未构成成功状态",
                ));
            }
        } else if self.applied_revision.is_some() {
            return Err(stream_contract_error("本轮尚未成功，不能声明已应用代次"));
        }
        if let Some(measured) = &self.observed.measured {
            if measured.stream_revision != self.stream_revision
                || !measured.presented_fps.is_finite()
                || measured.presented_fps < 0.0
            {
                return Err(stream_contract_error("呈现帧率不属于当前流代次"));
            }
        }
        Ok(())
    }
}
