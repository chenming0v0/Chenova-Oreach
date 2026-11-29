// SPDX-License-Identifier: AGPL-3.0-or-later

//! Sunshine / GameStream 配对与 HTTP API。
//!
//! 协议流程参照 moonlight-qt 的 `NvPairingManager` 与 `NvHTTP`（GPLv3 上游）
//! 重写：客户端使用 RSA 2048 自签证书，AES-128-ECB 加密挑战，
//! 通过 5 阶段配对换取服务器证书，之后用双向 TLS 调用 HTTPS API。

pub mod api;
pub mod crypto;
pub mod error;
pub mod http;
pub mod identity;
pub mod pairing;
pub mod xml;

pub use api::{
    AppEntry, HttpApi, LaunchOptions, LaunchResult, RemoteInputKey, ServerInfo, DEFAULT_HTTPS_PORT,
    DEFAULT_HTTP_PORT,
};
pub use error::PairingError;
pub use identity::ClientIdentity;
pub use pairing::{generate_pin, pair, PairOptions, PairedHost};
