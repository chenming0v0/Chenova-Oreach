// SPDX-License-Identifier: AGPL-3.0-only
use crate::error::{fail, io};
use oreach_media_api::*;
use std::{
    ffi::OsStr,
    fs::File,
    mem::{size_of, size_of_val, zeroed},
    os::windows::{ffi::OsStrExt, io::FromRawHandle},
    path::{Component, Path, Prefix},
    ptr::{null, null_mut},
};
use windows_sys::Win32::{
    Foundation::*,
    Security::*,
    System::{JobObjects::*, Pipes::CreatePipe, Threading::*},
    UI::WindowsAndMessaging::*,
};

pub(crate) fn wide(value: impl AsRef<OsStr>) -> Vec<u16> {
    value.as_ref().encode_wide().chain(Some(0)).collect()
}
/// 与随包 libvirtualhid 使用相同的系统入口判断原生触摸支持。
pub(crate) fn supports_native_touch() -> bool {
    use windows_sys::Win32::System::LibraryLoader::{GetModuleHandleA, GetProcAddress};
    unsafe {
        let user32 = GetModuleHandleA(c"user32.dll".as_ptr().cast());
        !user32.is_null()
            && [
                c"CreateSyntheticPointerDevice",
                c"InjectSyntheticPointerInput",
                c"DestroySyntheticPointerDevice",
            ]
            .iter()
            .all(|name| GetProcAddress(user32, name.as_ptr().cast()).is_some())
    }
}

fn sunshine_working_directory(path: &Path) -> Vec<u16> {
    let units = wide(path);
    // D3DCompileFromFile 无法在扩展路径下查找着色器的相对 include。
    match path.components().next() {
        Some(Component::Prefix(prefix)) => match prefix.kind() {
            Prefix::VerbatimDisk(_) => units[4..].to_vec(),
            Prefix::VerbatimUNC(..) => [b'\\' as u16; 2]
                .into_iter()
                .chain(units.into_iter().skip(8))
                .collect(),
            _ => units,
        },
        _ => units,
    }
}

pub(crate) struct Handle(pub HANDLE);
// 句柄只通过线程安全的内核操作共享；关闭由唯一所有者的 Drop 完成。
unsafe impl Send for Handle {}
unsafe impl Sync for Handle {}
impl Drop for Handle {
    fn drop(&mut self) {
        unsafe {
            CloseHandle(self.0);
        }
    }
}
fn last(action: &str) -> MediaError {
    io(
        MediaStage::HostPrepare,
        action,
        std::io::Error::last_os_error(),
    )
}

pub(crate) struct Child {
    job: Handle,
    process: Handle,
    pub pid: u32,
}
pub(crate) struct Pipes {
    pub stdin: File,
    pub stdout: File,
    pub stderr: File,
}
struct Attributes {
    storage: Vec<usize>,
}
impl Attributes {
    fn ptr(&mut self) -> LPPROC_THREAD_ATTRIBUTE_LIST {
        self.storage.as_mut_ptr().cast()
    }
}
impl Drop for Attributes {
    fn drop(&mut self) {
        unsafe {
            DeleteProcThreadAttributeList(self.ptr());
        }
    }
}

fn pipe(parent_writes: bool) -> MediaResult<(File, Handle)> {
    unsafe {
        let mut read = null_mut();
        let mut write = null_mut();
        let sa = SECURITY_ATTRIBUTES {
            nLength: size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: null_mut(),
            bInheritHandle: 1,
        };
        if CreatePipe(&mut read, &mut write, &sa, 0) == 0 {
            return Err(last("创建私有管道失败"));
        }
        let (parent, child) = if parent_writes {
            (Handle(write), Handle(read))
        } else {
            (Handle(read), Handle(write))
        };
        if SetHandleInformation(parent.0, HANDLE_FLAG_INHERIT, 0) == 0 {
            return Err(last("隔离管道继承失败"));
        }
        let file = File::from_raw_handle(parent.0);
        std::mem::forget(parent);
        Ok((file, child))
    }
}

impl Child {
    pub fn spawn(executable: &Path, config: &Path, private: &Path) -> MediaResult<(Self, Pipes)> {
        unsafe {
            let job = Handle(CreateJobObjectW(null(), null()));
            if job.0.is_null() {
                return Err(last("创建 Windows Job Object 失败"));
            }
            let mut limits: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = zeroed();
            limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
            if SetInformationJobObject(
                job.0,
                JobObjectExtendedLimitInformation,
                (&limits as *const JOBOBJECT_EXTENDED_LIMIT_INFORMATION).cast(),
                size_of_val(&limits) as u32,
            ) == 0
            {
                return Err(last("配置 Job 生命周期失败"));
            }
            let (stdin, child_in) = pipe(true)?;
            let (stdout, child_out) = pipe(false)?;
            let (stderr, child_err) = pipe(false)?;
            let mut bytes = 0;
            InitializeProcThreadAttributeList(null_mut(), 2, 0, &mut bytes);
            let mut attributes = Attributes {
                storage: vec![0; bytes.div_ceil(size_of::<usize>())],
            };
            if InitializeProcThreadAttributeList(attributes.ptr(), 2, 0, &mut bytes) == 0 {
                let error = last("初始化进程属性失败");
                let storage = std::mem::take(&mut attributes.storage);
                std::mem::forget(attributes);
                drop(storage);
                return Err(error);
            }
            let inherited = [child_in.0, child_out.0, child_err.0];
            let jobs = [job.0];
            // 创建时直接加入 Job，消除 spawn 后父进程崩溃留下未托管子进程的窗口。
            if UpdateProcThreadAttribute(
                attributes.ptr(),
                0,
                PROC_THREAD_ATTRIBUTE_HANDLE_LIST as usize,
                inherited.as_ptr().cast(),
                size_of_val(&inherited),
                null_mut(),
                null(),
            ) == 0
                || UpdateProcThreadAttribute(
                    attributes.ptr(),
                    0,
                    PROC_THREAD_ATTRIBUTE_JOB_LIST as usize,
                    jobs.as_ptr().cast(),
                    size_of_val(&jobs),
                    null_mut(),
                    null(),
                ) == 0
            {
                return Err(last("绑定 Job 与继承句柄失败"));
            }
            let mut startup: STARTUPINFOEXW = zeroed();
            startup.StartupInfo.cb = size_of::<STARTUPINFOEXW>() as u32;
            startup.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
            startup.StartupInfo.hStdInput = child_in.0;
            startup.StartupInfo.hStdOutput = child_out.0;
            startup.StartupInfo.hStdError = child_err.0;
            startup.lpAttributeList = attributes.ptr();
            let exe = wide(executable);
            let mut command = wide(format!(
                "\"{}\" \"{}\" -0",
                executable.display(),
                config.display()
            ));
            let cwd = sunshine_working_directory(executable.parent().unwrap());
            let mut environment: Vec<(std::ffi::OsString, std::ffi::OsString)> =
                std::env::vars_os()
                    .filter(|(k, _)| {
                        !k.to_string_lossy()
                            .eq_ignore_ascii_case("OREACH_PRIVATE_STATE_DIR")
                    })
                    .collect();
            environment.push((
                "OREACH_PRIVATE_STATE_DIR".into(),
                private.as_os_str().to_owned(),
            ));
            environment.sort_by_key(|(key, _)| key.to_string_lossy().to_uppercase());
            let mut block = Vec::<u16>::new();
            for (key, value) in environment {
                block.extend(key.encode_wide());
                block.push(b'=' as u16);
                block.extend(value.encode_wide());
                block.push(0);
            }
            block.push(0);
            let mut info: PROCESS_INFORMATION = zeroed();
            if CreateProcessW(
                exe.as_ptr(),
                command.as_mut_ptr(),
                null(),
                null(),
                1,
                CREATE_NO_WINDOW | CREATE_UNICODE_ENVIRONMENT | EXTENDED_STARTUPINFO_PRESENT,
                block.as_ptr().cast(),
                cwd.as_ptr(),
                &startup.StartupInfo,
                &mut info,
            ) == 0
            {
                return Err(last("启动随包 Sunshine 失败"));
            }
            let _thread = Handle(info.hThread);
            Ok((
                Self {
                    job,
                    process: Handle(info.hProcess),
                    pid: info.dwProcessId,
                },
                Pipes {
                    stdin,
                    stdout,
                    stderr,
                },
            ))
        }
    }
    pub fn exit_code(&self) -> MediaResult<Option<u32>> {
        unsafe {
            match WaitForSingleObject(self.process.0, 0) {
                WAIT_TIMEOUT => Ok(None),
                WAIT_OBJECT_0 => {
                    let mut code = 0;
                    if GetExitCodeProcess(self.process.0, &mut code) == 0 {
                        return Err(last("读取子进程退出码失败"));
                    }
                    Ok(Some(code))
                }
                _ => Err(last("检查子进程状态失败")),
            }
        }
    }
    pub fn request_close(&self) {
        unsafe {
            EnumWindows(Some(close_window), self.pid as isize);
        }
    }
    pub fn terminate(&self) -> MediaResult<()> {
        unsafe {
            if TerminateJobObject(self.job.0, 1) == 0 {
                return Err(last("终止 Sunshine Job 失败"));
            }
        }
        Ok(())
    }
    pub fn drained(&self) -> MediaResult<bool> {
        unsafe {
            let mut info: JOBOBJECT_BASIC_ACCOUNTING_INFORMATION = zeroed();
            if QueryInformationJobObject(
                self.job.0,
                JobObjectBasicAccountingInformation,
                (&mut info as *mut JOBOBJECT_BASIC_ACCOUNTING_INFORMATION).cast(),
                size_of_val(&info) as u32,
                null_mut(),
            ) == 0
            {
                return Err(last("检查 Job 清理状态失败"));
            }
            // Job 计数归零早于进程完成退出，此时套接字可能尚未关闭；进程句柄有信号才算真正退出。
            Ok(info.ActiveProcesses == 0 && self.exit_code()?.is_some())
        }
    }
}
unsafe extern "system" fn close_window(hwnd: HWND, pid: LPARAM) -> windows_sys::core::BOOL {
    let mut owner = 0;
    GetWindowThreadProcessId(hwnd, &mut owner);
    if owner == pid as u32 {
        let mut name = [0u16; 96];
        let len = GetClassNameW(hwnd, name.as_mut_ptr(), name.len() as i32);
        if String::from_utf16_lossy(&name[..len.max(0) as usize]) == "SunshineSessionMonitorClass" {
            PostMessageW(hwnd, WM_CLOSE, 0, 0);
        }
    }
    1
}

pub(crate) fn private_directory(path: &Path) -> MediaResult<()> {
    use windows_sys::Win32::Security::Authorization::*;
    std::fs::create_dir_all(path)
        .map_err(|e| io(MediaStage::HostPrepare, "创建私有 host 目录失败", e))?;
    unsafe {
        let mut token = null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
            return Err(last("读取当前用户失败"));
        }
        let token = Handle(token);
        let mut bytes = 0;
        GetTokenInformation(token.0, TokenUser, null_mut(), 0, &mut bytes);
        let mut buffer = vec![0usize; (bytes as usize).div_ceil(size_of::<usize>())];
        if GetTokenInformation(
            token.0,
            TokenUser,
            buffer.as_mut_ptr().cast(),
            bytes,
            &mut bytes,
        ) == 0
        {
            return Err(last("读取用户 SID 失败"));
        }
        let user = &*(buffer.as_ptr().cast::<TOKEN_USER>());
        let mut sid = null_mut();
        if ConvertSidToStringSidW(user.User.Sid, &mut sid) == 0 {
            return Err(last("转换用户 SID 失败"));
        }
        let mut len = 0;
        while *sid.add(len) != 0 {
            len += 1;
        }
        let sid_text = String::from_utf16_lossy(std::slice::from_raw_parts(sid, len));
        LocalFree(sid.cast());
        let sddl = wide(format!("D:P(A;OICI;FA;;;{sid_text})(A;OICI;FA;;;SY)"));
        let mut sd = null_mut();
        if ConvertStringSecurityDescriptorToSecurityDescriptorW(
            sddl.as_ptr(),
            1,
            &mut sd,
            null_mut(),
        ) == 0
        {
            return Err(last("生成私有 ACL 失败"));
        }
        let mut present = 0;
        let mut defaulted = 0;
        let mut dacl = null_mut();
        if GetSecurityDescriptorDacl(sd, &mut present, &mut dacl, &mut defaulted) == 0
            || present == 0
        {
            LocalFree(sd);
            return Err(last("读取私有 ACL 失败"));
        }
        // SetNamedSecurityInfo 同时向既有子文件传播可继承 ACL，保持持久 state 的隔离。
        let code = SetNamedSecurityInfoW(
            wide(path).as_ptr(),
            SE_FILE_OBJECT,
            DACL_SECURITY_INFORMATION | PROTECTED_DACL_SECURITY_INFORMATION,
            null_mut(),
            null_mut(),
            dacl,
            null(),
        );
        LocalFree(sd);
        if code != 0 {
            return Err(io(
                MediaStage::HostPrepare,
                "设置私有 ACL 失败",
                std::io::Error::from_raw_os_error(code as i32),
            ));
        }
    }
    Ok(())
}

pub(crate) fn normal_desktop() -> MediaResult<()> {
    use windows_sys::Win32::System::StationsAndDesktops::*;
    unsafe {
        let desktop = OpenInputDesktop(0, 0, DESKTOP_READOBJECTS);
        if desktop.is_null() {
            return Err(fail(
                MediaErrorCode::PermissionDenied,
                MediaStage::Permission,
                "当前输入桌面不可访问，请解锁并返回普通交互桌面",
            ));
        }
        let mut name = [0u16; 128];
        let mut needed = 0;
        let ok = GetUserObjectInformationW(
            desktop,
            UOI_NAME,
            name.as_mut_ptr().cast(),
            size_of_val(&name) as u32,
            &mut needed,
        );
        CloseDesktop(desktop);
        let end = name.iter().position(|v| *v == 0).unwrap_or(name.len());
        if ok == 0 || !String::from_utf16_lossy(&name[..end]).eq_ignore_ascii_case("Default") {
            return Err(fail(
                MediaErrorCode::PermissionDenied,
                MediaStage::Permission,
                "安全桌面或锁屏期间不能继续采集和输入",
            ));
        }
    }
    Ok(())
}
