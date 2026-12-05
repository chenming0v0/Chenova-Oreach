// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    config::{HostPaths, PrivateConfig},
    encoder::SelectedEncoder,
    error::{fail, io},
    native::Child,
    observation::{Observation, Scanner},
    ports,
};
use oreach_media_api::*;
use std::{
    fs::File,
    io::{Read, Write},
    sync::{Arc, Condvar, Mutex},
    thread::{self, JoinHandle},
    time::{Duration, Instant},
};

#[derive(Default)]
pub(crate) struct Wake {
    mutex: Mutex<()>,
    changed: Condvar,
}
impl Wake {
    pub fn notify(&self) {
        self.changed.notify_all();
    }
    pub fn wait(&self, duration: Duration) {
        let lock = self.mutex.lock().unwrap();
        let _ = self.changed.wait_timeout(lock, duration).unwrap();
    }
}
pub(crate) struct SunshineProcess {
    pub child: Child,
    endpoint: LocalGameStreamEndpoint,
    control_pipe: Option<Mutex<StreamPipe>>,
    stdin: Option<File>,
    pub observation: Arc<Mutex<Observation>>,
    readers: Vec<JoinHandle<()>>,
    wake: Arc<Wake>,
    exit_recorded: std::sync::atomic::AtomicBool,
}
impl SunshineProcess {
    pub fn spawn(paths: &HostPaths, config: &PrivateConfig, wake: Arc<Wake>) -> MediaResult<Self> {
        let control_pipe = if paths.integration()? == 3 {
            Some(StreamPipe::create(&config.private)?)
        } else {
            None
        };
        let (child, pipes) = Child::spawn(&paths.sunshine, &config.file, &config.private)?;
        let observation = Arc::new(Mutex::new(Observation::default()));
        if let Some(pipe) = &control_pipe {
            let mut seen = observation.lock().unwrap();
            seen.stream = crate::stream_change::StreamState::new(pipe.instance.clone());
            seen.stream_log = Some(
                File::create(config.private.join("oreach-stream-stdout.log"))
                    .map_err(|e| io(MediaStage::HostPrepare, "创建流生命周期观察记录失败", e))?,
            );
        }
        let mut value = Self {
            child,
            endpoint: config.endpoint.clone(),
            control_pipe: control_pipe.map(Mutex::new),
            stdin: Some(pipes.stdin),
            observation,
            readers: Vec::new(),
            exit_recorded: std::sync::atomic::AtomicBool::new(false),
            wake,
        };
        session_log::record(
            "host",
            "host.spawned",
            &format!("host_pid={}", value.child.pid),
            true,
        );
        value.reader(pipes.stdout, true)?;
        value.reader(pipes.stderr, false)?;
        Ok(value)
    }
    pub fn stream_command(
        &self,
        request: &serde_json::Value,
        timeout: Duration,
        check: impl Fn() -> MediaResult<()>,
    ) -> MediaResult<serde_json::Value> {
        let pipe = self.control_pipe.as_ref().ok_or_else(|| {
            fail(
                MediaErrorCode::Unsupported,
                MediaStage::Request,
                "此Sunshine没有流切换管道",
            )
        })?;
        pipe.lock().unwrap().request(
            self.child.pid,
            request,
            timeout,
            || {
                check()?;
                self.alive()
            },
            &self.wake,
        )
    }
    pub fn has_stream_pipe(&self) -> bool {
        self.control_pipe.is_some()
    }
    fn reader(&mut self, mut file: File, stdout: bool) -> MediaResult<()> {
        let observation = self.observation.clone();
        let wake = self.wake.clone();
        let pid = self.child.pid;
        let reader = thread::Builder::new()
            .name("oreach-sunshine-output".into())
            .spawn(move || {
                let mut scanner = Scanner::default();
                let mut bytes = [0u8; 4096];
                loop {
                    match file.read(&mut bytes) {
                        Ok(0) => break,
                        Ok(count) => {
                            scanner.feed(&bytes[..count], stdout, &mut observation.lock().unwrap());
                            wake.notify();
                        }
                        Err(error) if error.kind() == std::io::ErrorKind::Interrupted => continue,
                        Err(_) => break,
                    }
                }
                session_log::record(
                    "host",
                    "host.output_closed",
                    &format!("host_pid={pid} stdout={stdout}"),
                    true,
                );
                if stdout {
                    let mut seen = observation.lock().unwrap();
                    seen.modes.retire("stdout_closed");
                    seen.stream.retire();
                }
                wake.notify();
            })
            .map_err(|e| {
                io(
                    MediaStage::HostPrepare,
                    "启动 stdout/stderr 排空线程失败",
                    e,
                )
            })?;
        self.readers.push(reader);
        Ok(())
    }
    pub fn alive(&self) -> MediaResult<()> {
        if let Some(code) = self.child.exit_code()? {
            if !self
                .exit_recorded
                .swap(true, std::sync::atomic::Ordering::AcqRel)
            {
                session_log::record(
                    "host",
                    "host.exited",
                    &format!("host_pid={} exit_code={code}", self.child.pid),
                    true,
                );
            }
            self.observation
                .lock()
                .unwrap()
                .modes
                .retire("process_exited");
            self.observation.lock().unwrap().stream.retire();
            let diag = self
                .observation
                .lock()
                .unwrap()
                .diagnostics
                .iter()
                .cloned()
                .collect::<Vec<_>>()
                .join("；");
            let mut error = fail(
                MediaErrorCode::NativeFailure,
                MediaStage::HostPrepare,
                &format!("Sunshine 已退出，exit_code={code}；{diag}"),
            );
            error.upstream_code = Some(code as i32);
            return Err(error);
        }
        Ok(())
    }
    pub fn ready(
        &self,
        endpoint: &LocalGameStreamEndpoint,
        check: impl Fn() -> MediaResult<()>,
    ) -> MediaResult<SelectedEncoder> {
        let deadline = Instant::now() + Duration::from_secs(30);
        while Instant::now() < deadline {
            check()?;
            self.alive()?;
            let encoder = self.observation.lock().unwrap().ready_encoder()?;
            if encoder.is_some() {
                let mut owned = true;
                for port in [
                    endpoint.ports.http,
                    endpoint.ports.https,
                    endpoint.ports.rtsp,
                    endpoint.base_port + 1,
                ] {
                    owned &= ports::tcp_owned(self.child.pid, port)?;
                }
                // 上游 UDP 在实际 launch 后才绑定；Ready 检查真实 TCP，HostActive 再检查三路 UDP。
                if owned && ports::serverinfo(endpoint, &check).is_ok() {
                    check()?;
                    self.alive()?;
                    // serverinfo 等待期间可能收到探测/端口失败，返回前重新核对。
                    if let Some(encoder) = self.observation.lock().unwrap().ready_encoder()? {
                        return Ok(encoder);
                    }
                }
            }
            self.wake.wait(Duration::from_millis(50));
        }
        Err(fail(
            MediaErrorCode::Timeout,
            MediaStage::HostPrepare,
            "Sunshine 未在 30 秒内通过编码探测和 serverinfo/PID 就绪检查",
        ))
    }
    pub fn submit(&mut self, pin: &SecretPin) -> MediaResult<()> {
        let stdin = self.stdin.as_mut().ok_or_else(|| {
            fail(
                MediaErrorCode::InvalidState,
                MediaStage::Pairing,
                "PIN 管道已关闭",
            )
        })?;
        let mut bytes = zeroize::Zeroizing::new(pin.expose().as_bytes().to_vec());
        bytes.push(b'\n');
        stdin
            .write_all(&bytes)
            .and_then(|_| stdin.flush())
            .map_err(|e| io(MediaStage::Pairing, "向受控 Sunshine 提交 PIN 失败", e))
    }
    pub fn stop(&mut self) -> MediaResult<()> {
        session_log::record(
            "host",
            "host.stop_requested",
            &format!(
                "host_pid={} exit_code={:?}",
                self.child.pid,
                self.child.exit_code().ok().flatten()
            ),
            true,
        );
        self.observation.lock().unwrap().modes.retire("stopping");
        self.observation.lock().unwrap().stream.retire();
        self.control_pipe.take();
        // 关闭 stdin 解除 getline；窗口消息由本任务补丁转成上游 SIGINT 停止路径。
        self.stdin.take();
        self.child.request_close();
        let deadline = Instant::now() + Duration::from_secs(2);
        while !self.child.drained()? && Instant::now() < deadline {
            self.wake.wait(Duration::from_millis(25));
        }
        if !self.child.drained()? {
            session_log::record(
                "host",
                "host.force_terminate",
                &format!("host_pid={}", self.child.pid),
                true,
            );
            self.child.terminate()?;
        }
        let deadline = Instant::now() + Duration::from_secs(5);
        while !self.child.drained()? && Instant::now() < deadline {
            self.wake.wait(Duration::from_millis(25));
        }
        if !self.child.drained()? {
            return Err(fail(
                MediaErrorCode::Timeout,
                MediaStage::Stop,
                "Sunshine Job 尚未退出，保留停止状态供重试",
            ));
        }
        session_log::record(
            "host",
            "host.stopped",
            &format!(
                "host_pid={} exit_code={:?}",
                self.child.pid,
                self.child.exit_code().ok().flatten()
            ),
            true,
        );
        // 进程退出后内核仍可能在回收套接字；端口可重新绑定才算停止完成，超时留给下次 prepare 报告。
        let _ = ports::wait_free(&self.endpoint, || Ok(()));
        for reader in self.readers.drain(..) {
            reader.join().map_err(|_| {
                fail(
                    MediaErrorCode::Internal,
                    MediaStage::Stop,
                    "Sunshine 输出线程异常退出",
                )
            })?;
        }
        Ok(())
    }
}
impl Drop for SunshineProcess {
    fn drop(&mut self) {
        self.stdin.take();
        let _ = self.child.terminate();
        for reader in self.readers.drain(..) {
            let _ = reader.join();
        }
    }
}

/// PID核验绑定Child::spawn创建时已放入独占Job的实际子进程；PIN仍只走原stdin。
struct StreamPipe {
    handle: crate::native::Handle,
    instance: String,
    connected: bool,
    journal: File,
}
impl StreamPipe {
    fn record(&mut self, direction: &str, payload: &serde_json::Value) -> MediaResult<()> {
        // 本私有文件只含白名单交易与回执，不含管道名称、PIN或证书；普通Stop删除。
        writeln!(
            self.journal,
            "{}",
            serde_json::json!({"direction":direction,"payload":payload})
        )
        .and_then(|_| self.journal.flush())
        .map_err(|e| io(MediaStage::Request, "保存流控制观察失败", e))
    }
    fn create(private: &std::path::Path) -> MediaResult<Self> {
        use crate::native::{wide, Handle};
        use std::{mem::size_of, ptr::null_mut};
        use windows_sys::Win32::{
            Foundation::*,
            Security::{Authorization::*, *},
            Storage::FileSystem::*,
            System::{Pipes::*, Threading::*},
        };
        let instance = stream_id()?.to_string();
        let name = format!(r"\\.\pipe\oreach-stream-{instance}");
        unsafe {
            let mut token = null_mut();
            if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
                return Err(pipe_error());
            }
            let token = Handle(token);
            let mut bytes = 0;
            GetTokenInformation(token.0, TokenUser, null_mut(), 0, &mut bytes);
            let mut storage = vec![0usize; (bytes as usize).div_ceil(size_of::<usize>())];
            if GetTokenInformation(
                token.0,
                TokenUser,
                storage.as_mut_ptr().cast(),
                bytes,
                &mut bytes,
            ) == 0
            {
                return Err(pipe_error());
            }
            let user = &*storage.as_ptr().cast::<TOKEN_USER>();
            let mut sid = null_mut();
            if ConvertSidToStringSidW(user.User.Sid, &mut sid) == 0 {
                return Err(pipe_error());
            }
            let mut len = 0;
            while *sid.add(len) != 0 {
                len += 1;
            }
            let sid_text = String::from_utf16_lossy(std::slice::from_raw_parts(sid, len));
            LocalFree(sid.cast());
            let mut sd = null_mut();
            // 只允许本用户；禁止网络访问和继承，名称由系统GUID随机生成。
            if ConvertStringSecurityDescriptorToSecurityDescriptorW(
                wide(format!("D:P(A;;GA;;;{sid_text})")).as_ptr(),
                1,
                &mut sd,
                null_mut(),
            ) == 0
            {
                return Err(pipe_error());
            }
            let sa = SECURITY_ATTRIBUTES {
                nLength: size_of::<SECURITY_ATTRIBUTES>() as u32,
                lpSecurityDescriptor: sd,
                bInheritHandle: 0,
            };
            let raw = CreateNamedPipeW(
                wide(&name).as_ptr(),
                PIPE_ACCESS_DUPLEX | FILE_FLAG_FIRST_PIPE_INSTANCE,
                PIPE_TYPE_MESSAGE
                    | PIPE_READMODE_MESSAGE
                    | PIPE_NOWAIT
                    | PIPE_REJECT_REMOTE_CLIENTS,
                1,
                65536,
                65536,
                0,
                &sa,
            );
            LocalFree(sd);
            if raw == INVALID_HANDLE_VALUE {
                return Err(pipe_error());
            }
            let handle = Handle(raw);
            let settings = serde_json::json!({"pipe":name,"parent_pid":std::process::id(),"process_instance":instance});
            std::fs::write(
                private.join("oreach-stream-control.json"),
                settings.to_string(),
            )
            .map_err(|e| io(MediaStage::HostPrepare, "写入私有流控制接线失败", e))?;
            let journal = File::create(private.join("oreach-stream-events.jsonl"))
                .map_err(|e| io(MediaStage::HostPrepare, "创建流控制观察记录失败", e))?;
            Ok(Self {
                handle,
                instance,
                connected: false,
                journal,
            })
        }
    }
    fn request(
        &mut self,
        pid: u32,
        request: &serde_json::Value,
        timeout: Duration,
        check: impl Fn() -> MediaResult<()>,
        wake: &Wake,
    ) -> MediaResult<serde_json::Value> {
        use std::ptr::null_mut;
        use windows_sys::Win32::{Foundation::*, Storage::FileSystem::*, System::Pipes::*};
        let deadline = Instant::now() + timeout;
        let raw = request.to_string();
        if raw.len() > 16384 {
            return Err(fail(
                MediaErrorCode::InvalidInput,
                MediaStage::Request,
                "流命令过长",
            ));
        }
        loop {
            check()?;
            if Instant::now() >= deadline {
                return Err(fail(
                    MediaErrorCode::Timeout,
                    MediaStage::Request,
                    "等待流控制管道连接超时",
                ));
            }
            if self.connected {
                break;
            }
            unsafe {
                let connected = ConnectNamedPipe(self.handle.0, null_mut());
                if connected != 0 || GetLastError() == ERROR_PIPE_CONNECTED {
                    let mut actual = 0;
                    if GetNamedPipeClientProcessId(self.handle.0, &mut actual) == 0 || actual != pid
                    {
                        return Err(fail(
                            MediaErrorCode::Unauthorized,
                            MediaStage::Authorization,
                            "流管道客户端不属于当前Sunshine Job子进程",
                        ));
                    }
                    self.connected = true;
                } else if GetLastError() != ERROR_PIPE_LISTENING {
                    return Err(pipe_error());
                }
            }
            if !self.connected {
                wake.wait(Duration::from_millis(25));
            }
        }
        check()?;
        self.record("command", request)?;
        unsafe {
            let mut written = 0;
            if WriteFile(
                self.handle.0,
                raw.as_ptr(),
                raw.len() as u32,
                &mut written,
                null_mut(),
            ) == 0
                || written != raw.len() as u32
            {
                return Err(pipe_error());
            }
        }
        loop {
            check()?;
            if Instant::now() >= deadline {
                return Err(fail(
                    MediaErrorCode::Timeout,
                    MediaStage::Request,
                    "流控制命令等待超时",
                ));
            }
            unsafe {
                let mut available = 0;
                if PeekNamedPipe(
                    self.handle.0,
                    null_mut(),
                    0,
                    null_mut(),
                    &mut available,
                    null_mut(),
                ) == 0
                {
                    return Err(pipe_error());
                }
                if available > 0 {
                    let mut bytes = [0u8; 16384];
                    let mut count = 0;
                    if ReadFile(
                        self.handle.0,
                        bytes.as_mut_ptr(),
                        bytes.len() as u32,
                        &mut count,
                        null_mut(),
                    ) == 0
                    {
                        return Err(pipe_error());
                    }
                    let value: serde_json::Value = serde_json::from_slice(&bytes[..count as usize])
                        .map_err(|_| {
                            fail(
                                MediaErrorCode::NativeFailure,
                                MediaStage::Request,
                                "流控制回复格式错误",
                            )
                        })?;
                    if value["schema"] != "oreach.host-stream.local"
                        || value["version"] != 2
                        || value["kind"] != request["kind"]
                        || value["request_id"] != request["request_id"]
                        || value["permit_id"] != request["permit_id"]
                    {
                        return Err(fail(
                            MediaErrorCode::StaleGeneration,
                            MediaStage::Request,
                            "流控制回复身份不匹配",
                        ));
                    }
                    self.record("reply", &value)?;
                    check()?;
                    return Ok(value);
                }
            }
            wake.wait(Duration::from_millis(25));
        }
    }
}
fn pipe_error() -> MediaError {
    io(
        MediaStage::Request,
        "私有流控制管道失败",
        std::io::Error::last_os_error(),
    )
}
pub(crate) fn stream_id() -> MediaResult<StreamRequestId> {
    let id = unsafe { windows::Win32::System::Com::CoCreateGuid() }.map_err(|_| {
        fail(
            MediaErrorCode::NativeFailure,
            MediaStage::Request,
            "生成流许可标识失败",
        )
    })?;
    let tail: String = id.data4.iter().map(|v| format!("{v:02x}")).collect();
    StreamRequestId::new(format!(
        "{:08x}{:04x}{:04x}{tail}",
        id.data1, id.data2, id.data3
    ))
}
