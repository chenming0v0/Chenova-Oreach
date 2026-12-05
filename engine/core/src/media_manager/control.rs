// SPDX-License-Identifier: AGPL-3.0-only
use super::{
    authorization::{transport_error, MediaRouteAcceptor},
    failure,
};
use oreach_media_api::*;
use ornova::{MediaAcceptor, MediaRecvStream, MediaSendStream, MediaStream};
use std::{
    sync::{
        atomic::{AtomicBool, Ordering},
        Mutex,
    },
    time::{Duration, Instant},
};
use zeroize::Zeroizing;
#[derive(serde::Deserialize)]
#[serde(untagged)]
pub(crate) enum ControlMessage {
    Pair(PairingMessage),
    Offer(MediaOffer),
    Heartbeat(crate::tailnet_media::protocol::Heartbeat),
    #[serde(skip)]
    Features(super::stream_wire::Features),
    #[serde(skip)]
    Displays(super::stream_wire::DisplayCatalogFrame),
    #[serde(skip)]
    Stream(super::stream_wire::Envelope),
}
pub(crate) struct ControlWire {
    pub profile: StreamControlProfile,
    tailnet: Option<crate::tailnet_media::control::Control>,
    send: Mutex<Option<MediaSendStream>>,
    receive: Mutex<Source>,
    cancelled: AtomicBool,
    cancel: Mutex<Option<ornova::CancelHandle>>,
}
struct Source {
    reader: Option<Reader>,
    incoming: Option<(MediaAcceptor, MediaRouteAcceptor)>,
}
struct Reader {
    stream: MediaRecvStream,
    bytes: Zeroizing<Vec<u8>>,
    pending_size: Option<usize>,
}
impl Reader {
    fn new(stream: MediaRecvStream) -> Self {
        Self {
            stream,
            bytes: Zeroizing::new(Vec::new()),
            pending_size: None,
        }
    }
    fn exact(&mut self, count: usize, deadline: Instant) -> MediaResult<Zeroizing<Vec<u8>>> {
        while self.bytes.len() < count {
            let budget = deadline.saturating_duration_since(Instant::now());
            if budget.is_zero() {
                return Err(failure(
                    MediaErrorCode::Timeout,
                    MediaStage::Pairing,
                    "媒体控制消息等待超时",
                ));
            }
            let data = Zeroizing::new(
                self.stream
                    .read(budget)
                    .map_err(transport_error)?
                    .ok_or_else(|| {
                        failure(
                            MediaErrorCode::TransportClosed,
                            MediaStage::Pairing,
                            "媒体控制流已结束",
                        )
                    })?,
            );
            if self.bytes.len() + data.len() > MAX_CONTROL_BYTES + 16_388 {
                return Err(failure(
                    MediaErrorCode::InvalidInput,
                    MediaStage::Pairing,
                    "媒体控制缓冲超限",
                ));
            }
            self.bytes.extend_from_slice(&data);
        }
        let output = Zeroizing::new(self.bytes[..count].to_vec());
        // 清空原缓冲尾部，避免drain后的PIN残留在Vec容量内。
        let remaining = self.bytes[count..].to_vec();
        self.bytes.fill(0);
        self.bytes.clear();
        self.bytes.extend_from_slice(&remaining);
        let _clear = Zeroizing::new(remaining);
        Ok(output)
    }
}
impl ControlWire {
    pub(crate) fn tailnet(control: crate::tailnet_media::control::Control) -> Self {
        Self {
            profile: control.session.profile,
            tailnet: Some(control),
            send: Mutex::new(None),
            receive: Mutex::new(Source {
                reader: None,
                incoming: None,
            }),
            cancelled: AtomicBool::new(false),
            cancel: Mutex::new(None),
        }
    }
    pub(crate) fn heartbeat(
        &self,
        heartbeat: crate::tailnet_media::protocol::Heartbeat,
    ) -> MediaResult<()> {
        self.tailnet
            .as_ref()
            .ok_or_else(|| {
                failure(
                    MediaErrorCode::Unauthorized,
                    MediaStage::Authorization,
                    "QUIC不接受Tailnet保活",
                )
            })?
            .heartbeat(heartbeat)
    }
    pub fn outgoing(stream: MediaStream, profile: StreamControlProfile) -> Self {
        let cancel = stream.cancel_handle();
        let (send, receive) = stream.split();
        Self {
            tailnet: None,
            profile,
            send: Mutex::new(Some(send)),
            receive: Mutex::new(Source {
                reader: Some(Reader::new(receive)),
                incoming: None,
            }),
            cancelled: AtomicBool::new(false),
            cancel: Mutex::new(Some(cancel)),
        }
    }
    pub fn incoming(
        incoming: MediaAcceptor,
        route: MediaRouteAcceptor,
        profile: StreamControlProfile,
    ) -> Self {
        Self {
            profile,
            tailnet: None,
            send: Mutex::new(None),
            receive: Mutex::new(Source {
                reader: None,
                incoming: Some((incoming, route)),
            }),
            cancelled: AtomicBool::new(false),
            cancel: Mutex::new(None),
        }
    }
    pub fn send(&self, message: &PairingMessage) -> MediaResult<()> {
        self.send_json(message)
    }
    pub fn send_offer(&self, offer: &MediaOffer) -> MediaResult<()> {
        self.send_json(offer)
    }
    pub(crate) fn send_json(&self, message: &impl serde::Serialize) -> MediaResult<()> {
        if let Some(tailnet) = &self.tailnet {
            return tailnet.send(message);
        }
        if self.cancelled.load(Ordering::Acquire) {
            return Err(failure(
                MediaErrorCode::Cancelled,
                MediaStage::Pairing,
                "控制通道已取消",
            ));
        }
        let data = Zeroizing::new(serde_json::to_vec(message).map_err(|_| {
            failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Pairing,
                "配对消息无效",
            )
        })?);
        if data.len() > MAX_CONTROL_BYTES {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Pairing,
                "配对消息过长",
            ));
        }
        let mut guard = self.send.lock().unwrap();
        let send = guard.as_mut().ok_or_else(|| {
            failure(
                MediaErrorCode::InvalidState,
                MediaStage::Pairing,
                "尚未收到控制流",
            )
        })?;
        send.write(&(data.len() as u32).to_be_bytes())
            .map_err(transport_error)?;
        for chunk in data.chunks(16_384) {
            send.write(chunk).map_err(transport_error)?;
        }
        Ok(())
    }
    /// 独占读取；保留不完整头/body，允许超时后继续；每条消息遵守冻结帧格式。
    pub fn receive(&self) -> MediaResult<(ControlMessage, Zeroizing<Vec<u8>>)> {
        if let Some(tailnet) = &self.tailnet {
            let body = tailnet.receive()?;
            let message = super::stream_wire::decode(&body, self.profile)?;
            return Ok((message, body));
        }
        if self.cancelled.load(Ordering::Acquire) {
            return Err(failure(
                MediaErrorCode::Cancelled,
                MediaStage::Pairing,
                "控制通道已取消",
            ));
        }
        let mut source = self.receive.lock().unwrap();
        if let Some((incoming, _)) = source.incoming.as_mut() {
            let stream = incoming
                .accept_bi(Duration::from_millis(100))
                .map_err(transport_error)?;
            let cancel = stream.cancel_handle();
            let (send, receive) = stream.split();
            let mut cancel_slot = self.cancel.lock().unwrap();
            if self.cancelled.load(Ordering::Acquire) {
                cancel.cancel();
                return Err(failure(
                    MediaErrorCode::Cancelled,
                    MediaStage::Pairing,
                    "控制通道已取消",
                ));
            }
            *cancel_slot = Some(cancel);
            drop(cancel_slot);
            *self.send.lock().unwrap() = Some(send);
            source.reader = Some(Reader::new(receive));
            let (incoming, route) = source.incoming.take().unwrap();
            route.install(incoming);
        }
        let reader = source.reader.as_mut().unwrap();
        let deadline = Instant::now() + Duration::from_secs(30);
        let size = if let Some(size) = reader.pending_size {
            size
        } else {
            let header = reader.exact(4, deadline)?;
            let size = u32::from_be_bytes(header[..].try_into().unwrap()) as usize;
            reader.pending_size = Some(size);
            size
        };
        if size == 0 || size > MAX_CONTROL_BYTES {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                MediaStage::Pairing,
                "配对消息长度无效",
            ));
        }
        let body = reader.exact(size, deadline)?;
        reader.pending_size = None;
        let message = super::stream_wire::decode(&body, self.profile)?;
        Ok((message, body))
    }
    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
        if let Some(tailnet) = &self.tailnet {
            tailnet.session.channel.cancel();
        }
        if let Some(cancel) = self.cancel.lock().unwrap().as_ref() {
            cancel.cancel();
        }
    }
}
