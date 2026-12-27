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
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;
use zeroize::Zeroizing;

const MAX_RESPONSE: u64 = 1024 * 1024;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Input {
    pub(crate) url: String,
    pub(crate) certificate_pem: Option<String>,
    pub(crate) fingerprint: Option<String>,
    pub(crate) method: String,
    pub(crate) path: String,
    pub(crate) body: Option<Value>,
    pub(crate) token: Option<String>,
    #[serde(default)]
    pub(crate) persistent_session: bool,
    pub(crate) idempotency_key: Option<String>,
}

pub(crate) fn target(origin: &str, path: &str) -> Result<Url> {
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
    request_cancellable(input, &AtomicBool::new(false), None)
}

pub(crate) fn request_cancellable(
    input: Input,
    cancel: &AtomicBool,
    retry_after: Option<&std::sync::atomic::AtomicU64>,
) -> Result<Value> {
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .map_err(|_| Error::io())?;
    let result = runtime.block_on(async {
        let mut work = Box::pin(execute(input, retry_after));
        let deadline = std::time::Instant::now() + Duration::from_secs(10);
        loop {
            if cancel.load(Ordering::Acquire) {
                return Err(Error::new("cancelled", "控制面请求已取消"));
            }
            if std::time::Instant::now() >= deadline {
                return Err(Error::timeout());
            }
            match tokio::time::timeout(Duration::from_millis(25), work.as_mut()).await {
                Ok(value) => {
                    if cancel.load(Ordering::Acquire) {
                        return Err(Error::new("cancelled", "控制面请求已取消"));
                    }
                    return value;
                }
                Err(_) => continue,
            }
        }
    });
    runtime.shutdown_timeout(Duration::from_millis(50));
    result
}

async fn execute(
    input: Input,
    retry_after: Option<&std::sync::atomic::AtomicU64>,
) -> Result<Value> {
    let url = target(&input.url, &input.path)?;
    let method = match input.method.as_str() {
        "GET" => Method::GET,
        "POST" => Method::POST,
        "PUT" => Method::PUT,
        "PATCH" => Method::PATCH,
        "DELETE" => Method::DELETE,
        _ => return Err(Error::invalid("不支持此 HTTP 方法")),
    };
    let assistance = (input.path == "/v0/sessions" || input.path.ends_with("/assist_code"))
        && input
            .body
            .as_ref()
            .is_some_and(|v| v.get("target_device_code").is_some());
    let body = input
        .body
        .map(|mut value| {
            if !value.is_object() {
                return Err(Error::invalid("后端 body 必须是 JSON 对象"));
            }
            let encoded = serde_json::to_vec(&value);
            crate::control_plane::wipe_json(&mut value);
            let bytes = encoded.map_err(|_| Error::invalid("后端body无效"))?;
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
    if input.persistent_session {
        request = request.header("Prefer", "persistent-session");
    }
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
    if let Some(key) = input.idempotency_key {
        if key.len() != 32
            || !key
                .bytes()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
            || key.bytes().all(|b| b == b'0')
        {
            return Err(Error::invalid("幂等键必须是非零的16字节小写十六进制"));
        }
        request = request.header("Idempotency-Key", key);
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
    let retry_header = response
        .headers()
        .get("Retry-After")
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.parse::<u64>().ok());
    let limit = if status.is_success() {
        MAX_RESPONSE
    } else {
        16 * 1024
    };
    if response.content_length().is_some_and(|size| size > limit) {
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
        if bytes.len() as u64 + chunk.len() as u64 > limit {
            return Err(Error::new("io", "后端响应过大"));
        }
        bytes.extend_from_slice(&chunk);
    }
    if !status.is_success() {
        let document: Value = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
        let delay = retry_header
            .or_else(|| document["error"]["retry_after_seconds"].as_u64())
            .unwrap_or(30)
            .clamp(1, 86400);
        if let Some(retry) = retry_after {
            if status.as_u16() == 429 || status.as_u16() == 503 {
                retry.store(delay, Ordering::Release);
            }
        }
        if assistance
            && status.as_u16() == 401
            && document["error"]["code"] == "INVALID_CREDENTIALS"
        {
            return Err(Error::new(
                "assistance_credentials",
                "设备 ID 或验证码不正确",
            ));
        }
        return Err(http_error(status.as_u16(), &document));
    }
    if status.as_u16() == 204 && bytes.is_empty() {
        return Ok(json!({}));
    }
    serde_json::from_slice(&bytes).map_err(|_| Error::new("io", "后端成功响应不是有效 JSON"))
}

fn http_error(status: u16, body: &Value) -> Error {
    let code = match (status, body["error"]["code"].as_str().unwrap_or("")) {
        (401, _) => "unauthorized",
        (403, _) => "permission_denied",
        (429, _) => "rate_limited",
        (404, _) => "not_found",
        (410, "CURSOR_EXPIRED") => "cursor_expired",
        (410, "POLL_WINDOW_CLOSED") => "poll_window_closed",
        (410, "CHALLENGE_EXPIRED") => "challenge_expired",
        (410, _) => "session_expired",
        (409, "DEVICE_OFFLINE") => "device_offline",
        (409, "DEVICE_ID_CONFLICT") => "device_id_conflict",
        (409, "IDEMPOTENCY_CONFLICT") => "idempotency_conflict",
        (409, _) => "state_conflict",
        (422, _) => "unsupported",
        (400 | 413 | 415, _) => "invalid_input",
        _ => "unavailable",
    };
    // 不转发不可信服务端文本，防止凭据和候选进入 UI 错误或日志。
    Error::new(code, &format!("控制面请求失败（HTTP {status}，{code}）"))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn structured_failures_keep_classification_without_remote_secrets() {
        for (status, remote, expected) in [
            (401, "INVALID_CREDENTIALS", "unauthorized"),
            (403, "FORBIDDEN", "permission_denied"),
            (429, "QUOTA_EXCEEDED", "rate_limited"),
            (410, "CURSOR_EXPIRED", "cursor_expired"),
            (410, "POLL_WINDOW_CLOSED", "poll_window_closed"),
            (409, "DEVICE_OFFLINE", "device_offline"),
            (502, "", "unavailable"),
        ] {
            let error = http_error(
                status,
                &json!({"error":{"code":remote,"message":"a1_secret-d1_secret"}}),
            );
            assert_eq!(error.code, expected);
            assert!(!error.message.contains("secret"));
        }
    }
}
