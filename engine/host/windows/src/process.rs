// SPDX-License-Identifier: AGPL-3.0-only
use crate::{
    config::{HostPaths, PrivateConfig},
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
    stdin: Option<File>,
    pub observation: Arc<Mutex<Observation>>,
    readers: Vec<JoinHandle<()>>,
    wake: Arc<Wake>,
}
impl SunshineProcess {
    pub fn spawn(paths: &HostPaths, config: &PrivateConfig, wake: Arc<Wake>) -> MediaResult<Self> {
        let (child, pipes) = Child::spawn(&paths.sunshine, &config.file, &config.private)?;
        let observation = Arc::new(Mutex::new(Observation::default()));
        let mut value = Self {
            child,
            stdin: Some(pipes.stdin),
            observation,
            readers: Vec::new(),
            wake,
        };
        value.reader(pipes.stdout, true)?;
        value.reader(pipes.stderr, false)?;
        Ok(value)
    }
    fn reader(&mut self, mut file: File, stdout: bool) -> MediaResult<()> {
        let observation = self.observation.clone();
        let wake = self.wake.clone();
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
    ) -> MediaResult<String> {
        let deadline = Instant::now() + Duration::from_secs(30);
        while Instant::now() < deadline {
            check()?;
            self.alive()?;
            let encoder = {
                let seen = self.observation.lock().unwrap();
                if seen.port_failed {
                    return Err(fail(
                        MediaErrorCode::PortInUse,
                        MediaStage::HostPrepare,
                        "Sunshine 监听端口已占用",
                    ));
                }
                if seen.capture_failed {
                    return Err(fail(
                        MediaErrorCode::CaptureUnavailable,
                        MediaStage::HostPrepare,
                        "真实显示采集或软件编码探测失败",
                    ));
                }
                seen.encoder.clone().filter(|_| seen.integration)
            };
            if let Some(encoder) = encoder {
                if !encoder.ends_with("[software]") {
                    return Err(fail(
                        MediaErrorCode::CaptureUnavailable,
                        MediaStage::HostPrepare,
                        "软件编码探测失败，上游回退编码器不属于当前能力",
                    ));
                }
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
                    return Ok(encoder);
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
        // 关闭 stdin 解除 getline；窗口消息由本任务补丁转成上游 SIGINT 停止路径。
        self.stdin.take();
        self.child.request_close();
        let deadline = Instant::now() + Duration::from_secs(2);
        while !self.child.drained()? && Instant::now() < deadline {
            self.wake.wait(Duration::from_millis(25));
        }
        if !self.child.drained()? {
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
