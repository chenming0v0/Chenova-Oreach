// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::{Error, Result};
use crate::trust;
use reqwest::{
    header::{HeaderValue, AUTHORIZATION},
    redirect::Policy,
    Client, Method, Url,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::sync::atomic::Ordering;
use std::time::Duration;
use zeroize::Zeroizing;

const MAX_RESPONSE: u64 = 1024 * 1024;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Input {
    url: String,
    certificate_pem: Option<String>,
    fingerprint: Option<String>,
    method: String,
    path: String,
    body: Option<Value>,
    token: Option<String>,
}

fn target(origin: &str, path: &str) -> Result<Url> {
    let url = Url::parse(origin).map_err(|_| Error::invalid("服务器 URL 无效"))?;
    if url.scheme() != "https"
        || url.host_str().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.path() != "/"
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(Error::invalid(
            "服务器必须是无凭据、路径、查询和片段的 HTTPS origin",
        ));
    }
    let pathname = path.split('?').next().unwrap_or_default();
    if !(pathname == "/v0" || pathname.starts_with("/v0/"))
        || pathname.contains('%')
        || path.contains(['\\', '#'])
        || path.chars().any(|c| c.is_control())
        || pathname.split('/').any(|p| p == "." || p == "..")
        || pathname.contains("//")
    {
        return Err(Error::invalid("后端路径必须位于 /v0 且不得包含路径跳转"));
    }
    let target = url.join(path).map_err(|_| Error::invalid("后端路径无效"))?;
    if target.origin() != url.origin() {
        return Err(Error::invalid("禁止跨服务器请求"));
    }
    Ok(target)
}

pub fn request(input: Input) -> Result<Value> {
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .map_err(|_| Error::io())?;
    runtime.block_on(async {
        tokio::time::timeout(Duration::from_secs(10), execute(input))
            .await
            .map_err(|_| Error::timeout())?
    })
}

async fn execute(input: Input) -> Result<Value> {
    let url = target(&input.url, &input.path)?;
    let method = match input.method.as_str() {
        "GET" => Method::GET,
        "POST" => Method::POST,
        "PUT" => Method::PUT,
        "PATCH" => Method::PATCH,
        "DELETE" => Method::DELETE,
        _ => return Err(Error::invalid("不支持此 HTTP 方法")),
    };
    let body = input
        .body
        .map(|value| {
            if !value.is_object() {
                return Err(Error::invalid("后端 body 必须是 JSON 对象"));
            }
            let bytes = serde_json::to_vec(&value).map_err(|_| Error::invalid("后端 body 无效"))?;
            if bytes.len() > 16384 {
                return Err(Error::invalid("后端 body 不得超过 16 KiB"));
            }
            Ok(Zeroizing::new(bytes))
        })
        .transpose()?;
    let (tls, rejected) = trust::configure(
        input.certificate_pem.as_deref(),
        input.fingerprint.as_deref(),
    )?;
    // 每次请求独立构造客户端，凭据和信任配置不会进入另一服务器的连接池。
    let client = Client::builder()
        .https_only(true)
        .redirect(Policy::none())
        .no_proxy()
        .connect_timeout(Duration::from_secs(5))
        .timeout(Duration::from_secs(10))
        .use_preconfigured_tls(tls)
        .build()
        .map_err(|_| Error::io())?;
    let mut request = client
        .request(method, url)
        .header("Accept", "application/json");
    if let Some(token) = input.token {
        let token = Zeroizing::new(token);
        if token.len() > 8192 || token.is_empty() {
            return Err(Error::invalid("访问令牌长度无效"));
        }
        let header = Zeroizing::new(format!("Bearer {}", token.as_str()));
        let mut value =
            HeaderValue::from_str(&header).map_err(|_| Error::invalid("访问令牌含非法字符"))?;
        value.set_sensitive(true);
        request = request.header(AUTHORIZATION, value);
    }
    if let Some(body) = body {
        request = request
            .header("Content-Type", "application/json")
            .body(body.to_vec());
    }
    let mut response = request.send().await.map_err(|error| {
        if rejected.load(Ordering::Acquire) {
            Error::new("identity_changed", "服务器证书指纹、名称或有效期验证失败")
        } else if error.is_timeout() {
            Error::timeout()
        } else {
            Error::new("unavailable", "HTTPS 连接或证书验证失败")
        }
    })?;
    let status = response.status();
    if !status.is_success() {
        return Err(Error::new(
            "unavailable",
            &format!("后端返回 HTTP {}", status.as_u16()),
        ));
    }
    if response
        .content_length()
        .is_some_and(|size| size > MAX_RESPONSE)
    {
        return Err(Error::new("io", "后端响应过大"));
    }
    let mut bytes = Zeroizing::new(Vec::new());
    while let Some(chunk) = response.chunk().await.map_err(|error| {
        if error.is_timeout() {
            Error::timeout()
        } else {
            Error::new("io", "读取 HTTPS 响应失败")
        }
    })? {
        if bytes.len() as u64 + chunk.len() as u64 > MAX_RESPONSE {
            return Err(Error::new("io", "后端响应过大"));
        }
        bytes.extend_from_slice(&chunk);
    }
    if status.as_u16() == 204 && bytes.is_empty() {
        return Ok(json!({}));
    }
    serde_json::from_slice(&bytes).map_err(|_| Error::new("io", "后端成功响应不是有效 JSON"))
}
