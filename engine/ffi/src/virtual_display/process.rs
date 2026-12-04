// SPDX-License-Identifier: AGPL-3.0-only
use super::admin::ElevatedProcess;
use super::{failure, Package};
use crate::EngineError;
use oreach_media_api::MediaErrorCode;
use serde_json::Value;
use std::{
    ffi::c_void,
    io::{BufRead, BufReader, Read, Write},
    os::windows::{
        io::{AsRawHandle, FromRawHandle},
        process::CommandExt,
    },
    path::PathBuf,
    process::{Command, Stdio},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc::{self, Receiver},
        Arc, Mutex,
    },
    thread,
    time::{Duration, Instant},
};
const MAX_RESPONSE: u64 = 64 * 1024;
type HANDLE = *mut c_void;

#[link(name = "kernel32")]
extern "system" {
    fn CreateNamedPipeW(
        name: *const u16,
        open_mode: u32,
        pipe_mode: u32,
        instances: u32,
        out_size: u32,
        in_size: u32,
        timeout: u32,
        security: *mut c_void,
    ) -> HANDLE;
    fn ConnectNamedPipe(pipe: HANDLE, overlapped: *mut c_void) -> i32;
    fn SetNamedPipeHandleState(
        pipe: HANDLE,
        mode: *const u32,
        max_collection: *const u32,
        timeout: *const u32,
    ) -> i32;
    fn GetNamedPipeClientProcessId(pipe: HANDLE, process_id: *mut u32) -> i32;
    fn DisconnectNamedPipe(pipe: HANDLE) -> i32;
    fn WaitForSingleObject(handle: HANDLE, milliseconds: u32) -> u32;
    fn CloseHandle(handle: HANDLE) -> i32;
    fn GetLastError() -> u32;
}
#[link(name = "advapi32")]
extern "system" {
    fn SystemFunction036(buffer: *mut u8, length: u32) -> u8;
}

fn pipe_name() -> Result<String, EngineError> {
    let mut bytes = [0u8; 16];
    unsafe {
        if SystemFunction036(bytes.as_mut_ptr(), bytes.len() as u32) == 0 {
            return Err(failure(
                MediaErrorCode::Io,
                "无法生成副屏本机管理员通道身份",
            ));
        }
    }
    let id = bytes
        .iter()
        .map(|value| format!("{value:02x}"))
        .collect::<String>();
    Ok(format!("oreach-vdd-{id}"))
}
fn create_pipe(name: &str) -> Result<std::fs::File, EngineError> {
    let full_name = format!(r"\\.\pipe\{name}");
    let wide: Vec<u16> = full_name.encode_utf16().chain(Some(0)).collect();
    let handle = unsafe {
        CreateNamedPipeW(
            wide.as_ptr(),
            0x00000003,
            0x00000001 | 0x00000008 | 0x00000001,
            1,
            65536,
            65536,
            0,
            std::ptr::null_mut(),
        )
    };
    if handle.is_null() || handle as isize == -1 {
        return Err(failure(MediaErrorCode::Io, "创建副屏本机管理员通道失败"));
    }
    Ok(unsafe { std::fs::File::from_raw_handle(handle) })
}
fn connect_pipe(
    pipe: HANDLE,
    expected_pid: u32,
    mut check: impl FnMut() -> Result<(), EngineError>,
) -> Result<(), EngineError> {
    let deadline = Instant::now() + Duration::from_secs(30);
    loop {
        check()?;
        let connected = unsafe { ConnectNamedPipe(pipe, std::ptr::null_mut()) } != 0;
        if connected || unsafe { GetLastError() } == 535 {
            let mut process_id = 0;
            if unsafe { GetNamedPipeClientProcessId(pipe, &mut process_id) } == 0
                || process_id != expected_pid
            {
                return Err(failure(
                    MediaErrorCode::Unauthorized,
                    "副屏管理员通道客户端身份不匹配",
                ));
            }
            let mode = 0u32;
            if unsafe { SetNamedPipeHandleState(pipe, &mode, std::ptr::null(), std::ptr::null()) }
                == 0
            {
                return Err(failure(
                    MediaErrorCode::Io,
                    "副屏管理员通道切换为字节流失败",
                ));
            }
            return Ok(());
        }
        if Instant::now() >= deadline {
            return Err(failure(
                MediaErrorCode::Timeout,
                "副屏管理员 helper 未连接到本机通道",
            ));
        }
        thread::sleep(Duration::from_millis(25));
    }
}
fn wait_process(process: &mut ElevatedProcess, timeout: Duration) -> Result<bool, EngineError> {
    let deadline = Instant::now() + timeout;
    loop {
        if process.try_wait()?.is_some() {
            return Ok(true);
        }
        if timeout.is_zero() || Instant::now() >= deadline {
            return Ok(false);
        }
        thread::sleep(Duration::from_millis(25));
    }
}

struct Protocol {
    child: Mutex<ElevatedProcess>,
    input: Mutex<std::fs::File>,
    responses: Mutex<Receiver<Result<String, String>>>,
}

/// owner 持有 helper 到停止及 topology restore 都成功，错误时由 FFI 槽保留重试。
pub(in crate::assembly) struct Lease {
    package: Package,
    protocol: Arc<Protocol>,
    interrupted: AtomicBool,
    display_id: Mutex<Option<String>>,
    super_screen: bool,
}
impl Lease {
    pub(in crate::assembly) fn start(
        package: Package,
        width: u32,
        height: u32,
        hz: u32,
        super_screen: bool,
        mut check: impl FnMut() -> Result<(), EngineError>,
    ) -> Result<Self, EngineError> {
        if !(800..=1280).contains(&width)
            || !(600..=720).contains(&height)
            || !(24..=60).contains(&hz)
        {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                "副屏尺寸必须在当前 Sunshine 720p30 能力范围内",
            ));
        }
        check()?;
        let helper = package.verified_helper()?;
        package.recover()?;
        check()?;
        let pipe_name = pipe_name()?;
        let output = create_pipe(&pipe_name)?;
        let mut child =
            package.start_lease_broker(&helper, &pipe_name, width, height, hz, super_screen)?;
        let expected_pid = child.process_id();
        if let Err(error) = connect_pipe(output.as_raw_handle() as HANDLE, expected_pid, &mut check)
        {
            child.kill()?;
            if !wait_process(&mut child, Duration::from_secs(10))? {
                return Err(failure(
                    MediaErrorCode::Busy,
                    "管理员 helper 仍在回收，副屏 owner 继续保留",
                ));
            }
            package.recover()?;
            return Err(error);
        }
        let input = output
            .try_clone()
            .map_err(|_| failure(MediaErrorCode::Io, "副屏双向管理员通道复制失败"))?;
        let responses = response_reader(output)?;
        Ok(Self {
            package,
            protocol: Arc::new(Protocol {
                child: Mutex::new(child),
                input: Mutex::new(input),
                responses: Mutex::new(responses),
            }),
            interrupted: AtomicBool::new(false),
            display_id: Mutex::new(None),
            super_screen,
        })
    }
    pub(in crate::assembly) fn active_display_id(&self) -> Result<String, EngineError> {
        if let Some(value) = self.display_id.lock().unwrap().clone() {
            return Ok(value);
        }
        let response = self.receive(Duration::from_secs(20))?;
        if response["state"] == "failed" {
            let _ = unsafe {
                DisconnectNamedPipe(self.protocol.input.lock().unwrap().as_raw_handle() as HANDLE)
            };
            let mut child = self.protocol.child.lock().unwrap();
            if !wait_process(&mut child, Duration::from_secs(20))? {
                let _ = child.kill();
                if !wait_process(&mut child, Duration::from_secs(10))? {
                    return Err(failure(
                        MediaErrorCode::Busy,
                        "副屏 prepare 失败且管理员 helper 尚未回收，保留 owner",
                    ));
                }
            }
            self.package.recover()?;
            return Err(failure(
                MediaErrorCode::CaptureUnavailable,
                "副屏 helper 未创建有效显示器",
            ));
        }
        if response["state"] != "active" || response["virtual_display"] != true {
            return Err(failure(
                MediaErrorCode::CaptureUnavailable,
                "副屏 helper 没有确认真实活动显示器",
            ));
        }
        let expected_mode = if self.super_screen {
            "super_screen"
        } else {
            "extended_display"
        };
        if (self.super_screen || response.get("mode").is_some())
            && response.get("mode").and_then(Value::as_str) != Some(expected_mode)
        {
            return Err(failure(
                MediaErrorCode::CaptureUnavailable,
                "helper 返回的显示模式与请求不匹配",
            ));
        }
        let display_id = response
            .get("display")
            .and_then(|v| v.get("display_id"))
            .and_then(Value::as_str)
            .filter(|v| valid_display_id(v))
            .ok_or_else(|| {
                failure(
                    MediaErrorCode::CaptureUnavailable,
                    "副屏 helper 未返回有效的 Windows display_id",
                )
            })?
            .to_owned();
        if response
            .get("device_instance_id")
            .and_then(Value::as_str)
            .is_none_or(str::is_empty)
        {
            return Err(failure(
                MediaErrorCode::CaptureUnavailable,
                "副屏 helper 未返回本次设备实例身份",
            ));
        }
        *self.display_id.lock().unwrap() = Some(display_id.clone());
        Ok(display_id)
    }
    pub(in crate::assembly) fn is_super_screen(&self) -> bool {
        self.super_screen
    }
    pub(in crate::assembly) fn interrupt(&self) {
        self.interrupted.store(true, Ordering::Release);
        let _ = unsafe {
            DisconnectNamedPipe(self.protocol.input.lock().unwrap().as_raw_handle() as HANDLE)
        };
    }
    pub(in crate::assembly) fn stop_and_restore(&self) -> Result<(), EngineError> {
        let interrupted = self.interrupted.load(Ordering::Acquire);
        let exited = {
            let mut child = self.protocol.child.lock().unwrap();
            wait_process(
                &mut child,
                Duration::from_secs(if interrupted { 30 } else { 0 }),
            )?
        };
        if interrupted && !exited {
            return Err(failure(
                MediaErrorCode::Busy,
                "副屏管理员 broker 仍在退出，恢复 owner 保持占用",
            ));
        }
        if interrupted || exited {
            self.package.recover()?;
            return Ok(());
        }
        let stop_result = {
            let mut input = self.protocol.input.lock().unwrap();
            input.write_all(b"stop\n").and_then(|_| input.flush())
        };
        if stop_result.is_err() {
            let _ = unsafe {
                DisconnectNamedPipe(self.protocol.input.lock().unwrap().as_raw_handle() as HANDLE)
            };
            let exited = {
                let mut child = self.protocol.child.lock().unwrap();
                wait_process(&mut child, Duration::from_secs(30))?
            };
            if exited {
                self.package.recover()?;
                return Ok(());
            }
            return Err(failure(
                MediaErrorCode::Busy,
                "无法通知副屏 helper 停止；管理员进程仍活动，保留恢复 owner",
            ));
        }
        let response = self.receive(Duration::from_secs(20))?;
        if response["state"] != "restored" {
            return Err(failure(
                MediaErrorCode::Busy,
                "副屏 helper 未确认恢复原显示拓扑，owner 仍被保留",
            ));
        }
        let _ = unsafe {
            DisconnectNamedPipe(self.protocol.input.lock().unwrap().as_raw_handle() as HANDLE)
        };
        let deadline = Instant::now() + Duration::from_secs(10);
        loop {
            let status = self
                .protocol
                .child
                .lock()
                .unwrap()
                .try_wait()
                .map_err(|_| {
                    failure(
                        MediaErrorCode::Busy,
                        "检查副屏 helper 退出失败，owner 仍被保留",
                    )
                })?;
            match status {
                Some(0) => {
                    self.package.recover()?;
                    return Ok(());
                }
                Some(_) => {
                    self.package.recover()?;
                    return Ok(());
                }
                None if Instant::now() < deadline => thread::sleep(Duration::from_millis(25)),
                None => {
                    return Err(failure(
                        MediaErrorCode::Busy,
                        "副屏 helper 尚未退出，owner 仍被保留",
                    ))
                }
            }
        }
    }
    fn receive(&self, timeout: Duration) -> Result<Value, EngineError> {
        let result = self
            .protocol
            .responses
            .lock()
            .unwrap()
            .recv_timeout(timeout)
            .map_err(|_| {
                failure(
                    MediaErrorCode::Busy,
                    "副屏 helper 未及时返回状态，owner 仍被保留",
                )
            })?
            .map_err(|_| {
                failure(
                    MediaErrorCode::Busy,
                    "副屏 helper 已退出；需要恢复拓扑后才能释放 owner",
                )
            })?;
        serde_json::from_str(&result).map_err(|_| {
            failure(
                MediaErrorCode::NativeFailure,
                "副屏 helper 响应不是有效 JSON",
            )
        })
    }
}

fn valid_display_id(value: &str) -> bool {
    value
        .strip_prefix("\\\\.\\DISPLAY")
        .is_some_and(|n| !n.is_empty() && n.bytes().all(|b| b.is_ascii_digit()))
}
fn response_reader(
    output: impl std::io::Read + Send + 'static,
) -> Result<Receiver<Result<String, String>>, EngineError> {
    let (send, receive) = mpsc::channel();
    thread::Builder::new()
        .name("oreach-vdd-response".into())
        .spawn(move || {
            let mut reader = BufReader::new(output);
            loop {
                let mut bytes = Vec::new();
                let read = match (&mut reader)
                    .take(MAX_RESPONSE + 1)
                    .read_until(b'\n', &mut bytes)
                {
                    Ok(count) => count,
                    Err(_) => {
                        let _ = send.send(Err("read".into()));
                        break;
                    }
                };
                if read == 0 {
                    break;
                }
                if bytes.len() as u64 > MAX_RESPONSE {
                    let _ = send.send(Err("oversized".into()));
                    break;
                }
                if bytes.last() == Some(&b'\n') {
                    bytes.pop();
                }
                if bytes.last() == Some(&b'\r') {
                    bytes.pop();
                }
                let line = match String::from_utf8(bytes) {
                    Ok(value) => value,
                    Err(_) => {
                        let _ = send.send(Err("utf8".into()));
                        break;
                    }
                };
                if send.send(Ok(line)).is_err() {
                    break;
                }
            }
        })
        .map_err(|_| failure(MediaErrorCode::Io, "无法启动副屏 helper 状态读取线程"))?;
    Ok(receive)
}

pub(super) fn run_helper(
    helper: PathBuf,
    arguments: &[&str],
    timeout: Duration,
) -> Result<Value, EngineError> {
    let mut child = Command::new(helper)
        .args(arguments)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .creation_flags(0x08000000)
        .spawn()
        .map_err(|_| failure(MediaErrorCode::Io, "无法启动副屏 helper 命令"))?;
    let output = child
        .stdout
        .take()
        .ok_or_else(|| failure(MediaErrorCode::Io, "副屏 helper stdout 未建立"))?;
    let responses = response_reader(output)?;
    let deadline = Instant::now() + timeout;
    let value = responses
        .recv_timeout(timeout)
        .map_err(|_| failure(MediaErrorCode::Busy, "副屏 helper 命令超时"))?
        .map_err(|_| failure(MediaErrorCode::Busy, "副屏 helper 命令提前退出"))?;
    let value: Value = serde_json::from_str(&value).map_err(|_| {
        failure(
            MediaErrorCode::NativeFailure,
            "副屏 helper 响应不是有效 JSON",
        )
    })?;
    loop {
        match child
            .try_wait()
            .map_err(|_| failure(MediaErrorCode::Io, "检查副屏 helper 退出失败"))?
        {
            Some(status) if status.success() => return Ok(value),
            Some(_) => return Err(failure(MediaErrorCode::Io, "副屏 helper 命令失败")),
            None if Instant::now() < deadline => thread::sleep(Duration::from_millis(25)),
            None => {
                let _ = child.kill();
                return Err(failure(MediaErrorCode::Busy, "副屏 helper 命令没有退出"));
            }
        }
    }
}
