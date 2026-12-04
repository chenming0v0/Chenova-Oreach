// SPDX-License-Identifier: AGPL-3.0-only
use crate::*;
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::fmt;
use std::net::IpAddr;
use zeroize::Zeroizing;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct SchemaVersion;

impl Serialize for SchemaVersion {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.serialize_u32(SCHEMA_VERSION)
    }
}
impl<'de> Deserialize<'de> for SchemaVersion {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        match u32::deserialize(deserializer)? {
            SCHEMA_VERSION => Ok(Self),
            _ => Err(serde::de::Error::custom("不支持的媒体 schema_version")),
        }
    }
}

#[derive(Clone)]
pub struct SecretPin(Zeroizing<String>);
impl PartialEq for SecretPin {
    fn eq(&self, other: &Self) -> bool {
        self.expose() == other.expose()
    }
}
impl SecretPin {
    pub fn new(pin: String) -> MediaResult<Self> {
        let pin = Zeroizing::new(pin);
        if pin.len() != 4 || !pin.bytes().all(|v| v.is_ascii_digit()) {
            return Err(invalid(MediaStage::Pairing, "PIN 必须为四位 ASCII 数字"));
        }
        Ok(Self(pin))
    }
    /// 仅在上游配对调用和认证控制消息序列化时读取，不用于日志。
    pub fn expose(&self) -> &str {
        self.0.as_str()
    }
}
impl fmt::Debug for SecretPin {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("SecretPin([已隐藏])")
    }
}
impl Serialize for SecretPin {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.serialize_str(self.expose())
    }
}
impl<'de> Deserialize<'de> for SecretPin {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        Self::new(String::deserialize(deserializer)?).map_err(serde::de::Error::custom)
    }
}

pub(crate) fn required_option<'de, D, T>(deserializer: D) -> Result<Option<T>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer)
}
fn invalid(stage: MediaStage, detail: &str) -> MediaError {
    MediaError {
        code: MediaErrorCode::InvalidInput,
        stage,
        detail: detail.into(),
        retryable: false,
        upstream_code: None,
    }
}
impl fmt::Display for MediaError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{:?}/{:?}: {}", self.stage, self.code, self.detail)
    }
}
impl std::error::Error for MediaError {}

impl ChannelPorts {
    pub fn from_base(base: u16) -> MediaResult<Self> {
        if !(6..=65514).contains(&base) {
            return Err(invalid(
                MediaStage::Route,
                "GameStream base_port 必须在 6..=65514",
            ));
        }
        Ok(Self {
            http: base,
            https: base - 5,
            rtsp: base + 21,
            video: base + 9,
            control: base + 10,
            audio: base + 11,
        })
    }
}
impl LocalGameStreamEndpoint {
    pub fn from_base(address: IpAddr, base_port: u16) -> MediaResult<Self> {
        let value = Self {
            schema_version: SchemaVersion,
            address,
            base_port,
            ports: ChannelPorts::from_base(base_port)?,
        };
        value.validate()?;
        Ok(value)
    }
    pub fn validate(&self) -> MediaResult<()> {
        if !self.address.is_loopback() || self.ports != ChannelPorts::from_base(self.base_port)? {
            return Err(invalid(
                MediaStage::Route,
                "端点必须为 loopback 和完整同 base 六通道映射",
            ));
        }
        Ok(())
    }
}
impl MediaChannel {
    pub const fn wire_id(self) -> u8 {
        match self {
            Self::Http => 0,
            Self::Https => 1,
            Self::Rtsp => 2,
            Self::Video => 3,
            Self::Control => 4,
            Self::Audio => 5,
        }
    }
    pub const fn is_datagram(self) -> bool {
        self.wire_id() >= 3
    }
}
impl StreamOptions {
    pub fn validate(&self) -> MediaResult<()> {
        if self.width == 0
            || self.width > 32767
            || self.height == 0
            || self.height > 32767
            || self.fps == 0
            || self.fps > 240
            || self.bitrate_kbps == 0
            || ![8, 10].contains(&self.bit_depth)
            || !(256..=1024).contains(&self.packet_size)
            || !self.packet_size.is_multiple_of(16)
            || (self.hdr && self.bit_depth != 10)
            || (self.codec == VideoCodec::H264 && (self.bit_depth != 8 || self.hdr))
        {
            return Err(invalid(MediaStage::Request, "流参数或 codec/色深组合无效"));
        }
        Ok(())
    }
}
impl MediaOffer {
    pub fn validate_for(&self, lease: &LeaseDescriptor) -> MediaResult<()> {
        ChannelPorts::from_base(self.base_port)?;
        if self.session_id != lease.id || self.generation != lease.generation {
            return Err(MediaError {
                code: MediaErrorCode::StaleGeneration,
                stage: MediaStage::Authorization,
                detail: "offer 与当前认证租约不匹配".into(),
                retryable: false,
                upstream_code: None,
            });
        }
        if self.role != MediaRole::Host
            || self.protocol != "gamestream"
            || self.codecs.is_empty()
            || self.server_certificate_sha256.len() != 64
            || !self
                .server_certificate_sha256
                .bytes()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
            || self.app.app_name.is_empty()
            || self.app.app_id == Some(0)
        {
            return Err(invalid(
                MediaStage::Request,
                "offer 必须包含实际 host 能力和证书指纹",
            ));
        }
        Ok(())
    }
}
impl InputBatchRequest {
    pub fn validate(&self) -> MediaResult<()> {
        fn norm(v: f32) -> bool {
            v.is_finite() && (0.0..=1.0).contains(&v)
        }
        if self.events.is_empty() || self.events.len() > MAX_INPUT_BATCH {
            return Err(invalid(MediaStage::Input, "每批输入必须为 1..=32 项"));
        }
        for event in &self.events {
            let valid = match event {
                InputEvent::MouseAbsolute {
                    x,
                    y,
                    reference_width,
                    reference_height,
                } => {
                    norm(*x)
                        && norm(*y)
                        && (1..=32767).contains(reference_width)
                        && (1..=32767).contains(reference_height)
                }
                InputEvent::Key {
                    virtual_key,
                    modifiers,
                    ..
                } => *virtual_key <= 255 && *modifiers <= 15,
                InputEvent::Utf8Text { text } => {
                    !text.is_empty() && text.len() <= 1024 && !text.contains('\0')
                }
                InputEvent::Touch {
                    x,
                    y,
                    pressure,
                    contact_major,
                    contact_minor,
                    rotation_degrees,
                    ..
                } => {
                    norm(*x)
                        && norm(*y)
                        && norm(*pressure)
                        && norm(*contact_major)
                        && norm(*contact_minor)
                        && rotation_degrees.is_none_or(|v| v <= 360)
                }
                _ => true,
            };
            if !valid {
                return Err(invalid(MediaStage::Input, "输入坐标、键码或文本边界无效"));
            }
        }
        Ok(())
    }
}
