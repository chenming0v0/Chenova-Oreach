// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::{Error, Result};
use rand_core::{OsRng, RngCore};

// 应用数据报：类型一字节、随机请求标识十六字节、UTF-8 消息。
// Ornova 自身承担所有认证、握手、加密与重放保护。
pub const MAX_MESSAGE: usize = 495;

pub enum Frame {
    Probe { id: [u8; 16], message: String },
    Reply { id: [u8; 16], message: String },
    Close,
}

pub fn nonce() -> Result<[u8; 16]> {
    let mut bytes = [0u8; 16];
    OsRng.try_fill_bytes(&mut bytes).map_err(|_| Error::io())?;
    Ok(bytes)
}

pub fn encode(frame: &Frame) -> Result<Vec<u8>> {
    let (tag, id, message) = match frame {
        Frame::Probe { id, message } => (1u8, id, message),
        Frame::Reply { id, message } => (2u8, id, message),
        Frame::Close => return Ok(vec![3]),
    };
    if message.len() > MAX_MESSAGE {
        return Err(Error::invalid("诊断消息不得超过 495 个 UTF-8 字节"));
    }
    let mut bytes = Vec::with_capacity(17 + message.len());
    bytes.push(tag);
    bytes.extend_from_slice(id);
    bytes.extend_from_slice(message.as_bytes());
    Ok(bytes)
}

pub fn decode(bytes: &[u8]) -> Result<Frame> {
    if bytes == [3] {
        return Ok(Frame::Close);
    }
    if !(17..=512).contains(&bytes.len()) {
        return Err(Error::invalid("诊断报文长度无效"));
    }
    let id: [u8; 16] = bytes[1..17]
        .try_into()
        .map_err(|_| Error::invalid("诊断标识无效"))?;
    let message = std::str::from_utf8(&bytes[17..])
        .map_err(|_| Error::invalid("诊断消息不是 UTF-8"))?
        .to_owned();
    match bytes[0] {
        1 => Ok(Frame::Probe { id, message }),
        2 => Ok(Frame::Reply { id, message }),
        _ => Err(Error::invalid("诊断消息类型无效")),
    }
}
