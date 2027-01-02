// SPDX-License-Identifier: AGPL-3.0-only
use super::{now, number, polling, registration, text};
use crate::{backend, Error, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};
use zeroize::Zeroizing;

#[derive(Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Source {
    pub profile_id: String,
    pub url: String,
    pub fingerprint: Option<String>,
    pub certificate_pem: Option<String>,
}
impl Source {
    // HTTP请求参数与取消/退避状态在一个边界传入，保持调用方可核对凭据角色。
    #[allow(clippy::too_many_arguments)]
    pub fn request(
        &self,
        method: &str,
        path: &str,
        token: Option<&str>,
        body: Option<Value>,
        key: Option<String>,
        cancel: &AtomicBool,
        retry: Option<&AtomicU64>,
    ) -> Result<Value> {
        backend::request_cancellable(
            backend::Input {
                url: self.url.clone(),
                certificate_pem: self.certificate_pem.clone(),
                fingerprint: self.fingerprint.clone(),
                method: method.into(),
                path: path.into(),
                body,
                token: token.map(str::to_owned),
                persistent_session: false,
                idempotency_key: key,
            },
            cancel,
            retry,
        )
    }
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Registration {
    pub source: Source,
    pub token: Option<String>,
    pub username: Option<String>,
    pub password: Option<String>,
    pub display_name: String,
    pub platform: String,
    pub same_account_host: bool,
}
pub(crate) struct State {
    pub lease: Value,
    pub listening_until: u64,
    pub polling_until: u64,
    pub heartbeat_at: Instant,
    pub poll_at: Instant,
    pub cursor: Option<String>,
    pub recover_cursor: bool,
    pub sessions: HashMap<String, Value>,
    pub heartbeat_error: Option<Error>,
    pub mailbox_error: Option<Error>,
}
impl State {
    fn new(same_account_host: bool) -> Self {
        let start = Instant::now();
        Self {
            lease: json!({}),
            listening_until: 0,
            polling_until: 0,
            heartbeat_at: if same_account_host {
                start
            } else {
                start + Duration::from_secs(30)
            },
            poll_at: start,
            cursor: None,
            recover_cursor: false,
            sessions: HashMap::new(),
            heartbeat_error: None,
            mailbox_error: None,
        }
    }

    fn account_verified(&mut self) {
        // 普通账号校验也会同步令牌，不能因此抢跑服务器的 30 秒续租间隔。
        if self
            .heartbeat_error
            .as_ref()
            .is_some_and(|e| e.code == "unauthorized")
        {
            self.heartbeat_error = None;
            self.heartbeat_at = Instant::now();
        }
    }

    pub(super) fn mailbox_failed(&mut self, error: Error, retry_at: Instant) {
        self.poll_at = self.poll_at.max(retry_at);
        self.mailbox_error = Some(error);
    }

    fn live_device(&self, mut device: Value, registered: bool, at: u64) -> (Value, u64) {
        // 登记回包只反映登记那一刻。在线和监听必须来自仍有效的本机租约。
        let expires = self.lease["lease_expires_at"].as_u64();
        let online = registered && expires.is_some_and(|until| until > at);
        let listening_until = if online && self.listening_until > at {
            self.listening_until
        } else {
            0
        };
        if let Some(expires) = expires {
            device["lease_expires_at"] = json!(expires);
        }
        device["online"] = json!(online);
        device["accepting_sessions"] = json!(listening_until > 0);
        (device, listening_until)
    }
}

// 每种只读设备查询各限一个在途请求。慢线路查询不能占用列表、邮箱和会话的互斥锁。
#[derive(Default)]
struct DeviceQueries {
    list: Mutex<()>,
    detail: Mutex<()>,
}
impl DeviceQueries {
    fn gate(&self, method: &str, path: &str) -> Option<&Mutex<()>> {
        if method != "GET" {
            return None;
        }
        let name = path.split('?').next()?;
        if name == "/v0/devices" {
            return Some(&self.list);
        }
        let id = name.strip_prefix("/v0/devices/")?;
        (!id.is_empty() && !id.contains('/')).then_some(&self.detail)
    }
}

type DecisionRecord = (String, u64, bool, String, super::SessionGrant);
type TransportCancellation = (Arc<AtomicBool>, ornova::CancelHandle);
pub(crate) struct Profile {
    pub source: Source,
    pub source_kind: String,
    pub instance: String,
    pub account: Value,
    pub capabilities: Value,
    pub device: Value,
    pub epoch: String,
    pub expires_at: u64,
    account_token: Mutex<Zeroizing<String>>,
    pub device_token: Zeroizing<String>,
    pub cancel: Arc<AtomicBool>,
    pub retry_after: AtomicU64,
    io: Mutex<()>,
    device_queries: DeviceQueries,
    pub lease_io: Mutex<()>,
    pub desired_listen: AtomicU64,
    pub same_account_host: bool,
    pub assist_invitation: Mutex<Option<(String, u64)>>,
    pub decisions: Mutex<HashMap<String, DecisionRecord>>,
    pub state: Mutex<State>,
    pub transport: Mutex<Option<TransportCancellation>>,
    pub established: AtomicBool,
    pub active_reference: Mutex<Option<super::AuthenticatedSessionRef>>,
    pub active_session: Mutex<Option<String>>,
    pub approved: Mutex<HashMap<String, super::grant::LocalApproval>>,
    pub decision_io: Mutex<()>,
    pub registry: crate::coordination::ContextRegistry,
}
impl Profile {
    pub fn account_token(&self) -> Zeroizing<String> {
        self.account_token
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }
    pub fn update_account_token(&self, token: &str) {
        *self.account_token.lock().unwrap_or_else(|e| e.into_inner()) =
            Zeroizing::new(token.to_owned());
        self.state
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .account_verified();
    }
    pub fn check(&self) -> Result<()> {
        if self.cancel.load(Ordering::Acquire) || now()? >= self.expires_at {
            return Err(Error::new("unauthorized", "设备凭据已失效或配置已退出"));
        }
        Ok(())
    }
    pub fn stop(&self) {
        self.cancel.store(true, Ordering::Release);
        self.desired_listen.store(0, Ordering::Release);
        self.cancel_transport();
        let mut s = self.state.lock().unwrap_or_else(|e| e.into_inner());
        s.sessions.clear();
        self.approved
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
        s.cursor = None;
        s.listening_until = 0;
        s.polling_until = 0;
    }
    pub fn cancel_transport(&self) {
        if let Some(reference) = self
            .active_reference
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            reference.revoke();
        }
        if let Some((flag, signal)) = self
            .transport
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take()
        {
            flag.store(true, Ordering::Release);
            signal.cancel();
        }
    }
    pub fn api(
        &self,
        method: &str,
        path: &str,
        body: Option<Value>,
        key: Option<String>,
    ) -> Result<Value> {
        self.api_cancel(method, path, body, key, &self.cancel)
    }
    pub fn api_cancel(
        &self,
        method: &str,
        path: &str,
        body: Option<Value>,
        key: Option<String>,
        cancel: &AtomicBool,
    ) -> Result<Value> {
        let query = self.device_queries.gate(method, path);
        let io = query.unwrap_or(&self.io);
        let _lock = loop {
            if cancel.load(Ordering::Acquire) {
                return Err(Error::new("cancelled", "控制面请求已取消"));
            }
            self.check()?;
            match io.try_lock() {
                Ok(lock) => break lock,
                Err(std::sync::TryLockError::WouldBlock) => {
                    std::thread::sleep(std::time::Duration::from_millis(25))
                }
                Err(_) => return Err(Error::io()),
            }
        };
        self.check()?;
        let result = self.source.request(
            method,
            path,
            Some(&self.device_token),
            body,
            key,
            cancel,
            // 单次设备查询的限流响应不能覆盖后台续租和邮箱的 Retry-After。
            query.is_none().then_some(&self.retry_after),
        );
        if result
            .as_ref()
            .is_err_and(|e| e.code == "unauthorized" || e.code == "permission_denied")
        {
            self.stop();
            return result;
        }
        self.check()?;
        result
    }
    pub fn mutation(
        &self,
        method: &str,
        path: &str,
        body: Value,
        key: Option<String>,
        cancel: &AtomicBool,
    ) -> Result<Value> {
        let first = self.api_cancel(method, path, Some(body.clone()), key.clone(), cancel);
        if !first
            .as_ref()
            .is_err_and(|e| matches!(e.code.as_str(), "timeout" | "unavailable"))
        {
            return first;
        }
        // 只重试同一正文和幂等键；429交由调用方按Retry-After退避。
        for _ in 0..10 {
            self.check()?;
            if cancel.load(Ordering::Acquire) {
                return Err(Error::new("cancelled", "控制面请求已取消"));
            }
            std::thread::sleep(std::time::Duration::from_millis(25));
        }
        self.api_cancel(method, path, Some(body), key, cancel)
    }
    pub fn public(&self) -> Value {
        let s = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let time = now().unwrap_or(u64::MAX);
        let registered = !self.cancel.load(Ordering::Acquire) && self.expires_at > time;
        let (device, listening_until) = s.live_device(self.device.clone(), registered, time);
        let error = s.heartbeat_error.as_ref().or(s.mailbox_error.as_ref());
        json!({"profile_id":self.source.profile_id,"source":self.source_kind,"origin":self.source.url,"server_instance_id":self.instance,
            "account":self.account,"device":device,"registered":registered,
            "expires_at":self.expires_at,"lease":s.lease,"listening_until":listening_until,
            "polling_until":s.polling_until,"sessions":s.sessions.values().cloned().collect::<Vec<_>>(),"error":error})
    }
}
pub(super) fn register(
    identity: &ornova::Identity,
    mut input: Registration,
    cancel: Arc<AtomicBool>,
    source_kind: &str,
) -> Result<Arc<Profile>> {
    input.source.url = backend::target(&input.source.url, "/v0")?
        .origin()
        .ascii_serialization();
    if input.display_name.is_empty()
        || input.display_name.len() > 128
        || input.display_name.chars().count() > 64
        || !["windows", "android"].contains(&input.platform.as_str())
    {
        return Err(Error::invalid("设备名称或平台无效"));
    }
    let source = input.source.clone();
    let token = if let Some(t) = input.token.take() {
        if input.username.is_some() || input.password.is_some() {
            return Err(Error::invalid("账号令牌与密码登录不能混用"));
        }
        Zeroizing::new(t)
    } else {
        let password = Zeroizing::new(
            input
                .password
                .take()
                .ok_or_else(|| Error::invalid("缺少密码"))?,
        );
        let username = input
            .username
            .take()
            .ok_or_else(|| Error::invalid("缺少账号"))?;
        let mut login = source.request(
            "POST",
            "/v0/auth/login",
            None,
            Some(json!({"username":username,"password":password.as_str()})),
            None,
            &cancel,
            None,
        )?;
        secret(&mut login, "access_token")?
    };
    if !token.starts_with("a1_") || token.len() != 46 {
        return Err(Error::invalid("必须使用账号令牌登记"));
    }
    let account = source.request(
        "GET",
        "/v0/account",
        Some(&token),
        None,
        None,
        &cancel,
        None,
    )?;
    let account_id = text(&account, "account_id")?;
    super::hex_bytes::<16>(account_id)?;
    let capabilities =
        source.request("GET", "/v0/capabilities", None, None, None, &cancel, None)?;
    let instance = text(&capabilities, "server_instance_id")?.to_owned();
    super::hex_bytes::<16>(&instance)?;
    if capabilities["features"]["devices"] != true
        || capabilities["features"]["signaling_mailbox"] != true
        || !capabilities["wire_versions"]
            .as_array()
            .is_some_and(|v| v.iter().any(|x| x == ornova::PROTOCOL))
    {
        return Err(Error::new("unsupported", "后端未启用当前设备协调协议"));
    }
    let identity_key =
        json!({"algorithm":"Ed25519","public_key":URL_SAFE_NO_PAD.encode(identity.public_key())});
    let challenge = source.request(
        "POST",
        "/v0/device_challenges",
        Some(&token),
        Some(json!({"device_id":identity.device_id(),"identity_key":identity_key})),
        None,
        &cancel,
        None,
    )?;
    let proof = registration::proof(
        identity,
        &challenge,
        &source.url,
        &instance,
        account_id,
        now()?,
    )?;
    let mut registered=source.request("POST","/v0/devices",Some(&token),Some(json!({"challenge_id":text(&challenge,"challenge_id")?,"device_id":identity.device_id(),"identity_key":identity_key,"proof":proof,"display_name":input.display_name,"platform":input.platform})),None,&cancel,None)?;
    let device_token = secret(&mut registered, "device_token")?;
    let expires_at = number(&registered, "expires_at")?;
    if !device_token.starts_with("d1_")
        || device_token.len() != 46
        || expires_at <= now()?
        || registered["device"]["device_id"] != identity.device_id()
        || registered["device"]["identity_key"]["public_key"] != identity_key["public_key"]
    {
        return Err(Error::new("identity_changed", "登记响应设备身份不符"));
    }
    let p = Arc::new(Profile {
        source,
        source_kind: source_kind.into(),
        instance,
        account,
        capabilities,
        device: registered["device"].take(),
        epoch: super::random_id()?,
        expires_at,
        account_token: Mutex::new(token),
        device_token,
        cancel,
        retry_after: AtomicU64::new(30),
        io: Mutex::new(()),
        device_queries: DeviceQueries::default(),
        lease_io: Mutex::new(()),
        desired_listen: AtomicU64::new(0),
        same_account_host: input.same_account_host,
        assist_invitation: Mutex::new(None),
        decisions: Mutex::new(HashMap::new()),
        decision_io: Mutex::new(()),
        state: Mutex::new(State::new(input.same_account_host)),
        transport: Mutex::new(None),
        established: AtomicBool::new(false),
        active_reference: Mutex::new(None),
        active_session: Mutex::new(None),
        approved: Mutex::new(HashMap::new()),
        registry: Default::default(),
    });
    // 回收同一设备旧进程留下的会话，再由当前进程续租。
    polling::recover_previous(&p)?;
    Ok(p)
}

fn secret(v: &mut Value, key: &str) -> Result<Zeroizing<String>> {
    match v[key].take() {
        Value::String(s) => Ok(Zeroizing::new(s)),
        _ => Err(Error::new("invalid_response", "凭据响应无效")),
    }
}

impl Drop for Registration {
    fn drop(&mut self) {
        use zeroize::Zeroize;
        if let Some(v) = &mut self.token {
            v.zeroize();
        }
        if let Some(v) = &mut self.password {
            v.zeroize();
        }
    }
}

#[cfg(test)]
#[path = "profile_tests.rs"]
mod tests;
