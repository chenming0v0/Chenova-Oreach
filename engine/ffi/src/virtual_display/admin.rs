// SPDX-License-Identifier: AGPL-3.0-only
use super::{failure, Package};
use crate::EngineError;
use base64::{engine::general_purpose::STANDARD, Engine as _};
use oreach_media_api::MediaErrorCode;
use std::{
    ffi::c_void,
    os::windows::{ffi::OsStrExt, process::CommandExt},
    path::{Path, PathBuf},
    process::Command,
};

const INF_SHA256: &str = "550d211fe481e74dfe3f9d724ed78be48b3a9113405965d683d9373e8d672f5d";
const DLL_SHA256: &str = "c9ca837f57a98fbd43bc416a7f535a95843626e7759eaf85cf0cd7ce334dbb05";
const CAT_SHA256: &str = "08a0093fc9b2e32b287a6f8a77ca4de0a31830d29fc33d2b13a918dc859468f6";
const SIGNER_SHA256: &str = "69dfd3e1cbd49f039463edfe4c0d876c1dc7fdcd3aef08700a41355dc6c15fdb";

pub(super) fn is_elevated() -> bool {
    const TOKEN_QUERY: u32 = 0x0008;
    const TOKEN_ELEVATION: u32 = 20;
    unsafe {
        let mut token = std::ptr::null_mut();
        if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
            return false;
        }
        let mut elevated = 0u32;
        let mut size = 0;
        let ok = GetTokenInformation(
            token,
            TOKEN_ELEVATION,
            (&mut elevated as *mut u32).cast(),
            std::mem::size_of::<u32>() as u32,
            &mut size,
        ) != 0;
        CloseHandle(token);
        ok && elevated != 0
    }
}

#[repr(C)]
struct ShellExecuteInfoW {
    cb_size: u32,
    mask: u32,
    hwnd: *mut c_void,
    verb: *const u16,
    file: *const u16,
    parameters: *const u16,
    directory: *const u16,
    show: i32,
    instance: *mut c_void,
    id_list: *mut c_void,
    class: *const u16,
    class_key: *mut c_void,
    hot_key: u32,
    icon: *mut c_void,
    process: *mut c_void,
}
#[link(name = "shell32")]
extern "system" {
    fn ShellExecuteExW(info: *mut ShellExecuteInfoW) -> i32;
}
#[link(name = "kernel32")]
extern "system" {
    fn GetCurrentProcess() -> *mut c_void;
    fn WaitForSingleObject(handle: *mut c_void, milliseconds: u32) -> u32;
    fn GetExitCodeProcess(handle: *mut c_void, code: *mut u32) -> i32;
    fn GetProcessId(handle: *mut c_void) -> u32;
    fn CloseHandle(handle: *mut c_void) -> i32;
    fn GetLastError() -> u32;
    fn TerminateProcess(handle: *mut c_void, exit_code: u32) -> i32;
}
#[link(name = "advapi32")]
extern "system" {
    fn OpenProcessToken(process: *mut c_void, access: u32, token: *mut *mut c_void) -> i32;
    fn GetTokenInformation(
        token: *mut c_void,
        class: u32,
        value: *mut c_void,
        length: u32,
        used: *mut u32,
    ) -> i32;
}

pub(super) struct ElevatedProcess {
    handle: *mut c_void,
    finished: bool,
}
unsafe impl Send for ElevatedProcess {}
impl ElevatedProcess {
    pub(super) fn process_id(&self) -> u32 {
        unsafe { GetProcessId(self.handle) }
    }
    pub(super) fn try_wait(&mut self) -> Result<Option<u32>, EngineError> {
        if self.finished {
            return Ok(Some(0));
        }
        unsafe {
            match WaitForSingleObject(self.handle, 0) {
                258 => Ok(None),
                0 => {
                    let mut code = 1;
                    if GetExitCodeProcess(self.handle, &mut code) == 0 {
                        return Err(failure(
                            MediaErrorCode::Io,
                            "无法读取副屏管理员 helper 退出码",
                        ));
                    }
                    self.finished = true;
                    Ok(Some(code))
                }
                _ => Err(failure(
                    MediaErrorCode::Io,
                    "无法检查副屏管理员 helper 进程",
                )),
            }
        }
    }
    pub(super) fn kill(&mut self) -> Result<(), EngineError> {
        if self.finished {
            return Ok(());
        }
        unsafe {
            if TerminateProcess(self.handle, 1) == 0 && WaitForSingleObject(self.handle, 0) != 0 {
                return Err(failure(MediaErrorCode::Io, "无法终止副屏管理员 helper"));
            }
        }
        Ok(())
    }
}
impl Drop for ElevatedProcess {
    fn drop(&mut self) {
        if !self.finished {
            let _ = self.kill();
        }
        unsafe {
            CloseHandle(self.handle);
        }
    }
}

impl Package {
    pub(super) fn start_lease_broker(
        &self,
        helper: &Path,
        pipe_name: &str,
        width: u32,
        height: u32,
        hz: u32,
        super_screen: bool,
    ) -> Result<ElevatedProcess, EngineError> {
        if !pipe_name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-')
        {
            return Err(failure(
                MediaErrorCode::InvalidInput,
                "副屏管理员通道名称无效",
            ));
        }
        let helper = helper
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Unsupported, "随包副屏 helper 缺失"))?;
        let state = self
            .private
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Io, "副屏私有状态目录缺失"))?;
        let helper = ps_string(&helper)?;
        let state = ps_string(&state)?;
        let pipe = ps_string(Path::new(pipe_name))?;
        let script = format!(concat!(
            "$ErrorActionPreference='Stop'; $exe={helper}; $state={state}; $pipeName={pipe}; ",
            "$psi=New-Object Diagnostics.ProcessStartInfo; $psi.FileName=$exe; ",
            "$q='\"'+$state+'\"'; $mode='{mode}'; $psi.Arguments=$mode+' '+$q+' {width} {height} {hz}'; ",
            "$psi.UseShellExecute=$false; $psi.CreateNoWindow=$true; $psi.RedirectStandardInput=$true; ",
            "$psi.RedirectStandardOutput=$true; $psi.RedirectStandardError=$true; ",
            "$pipe=[IO.Pipes.NamedPipeClientStream]::new('.', $pipeName, [IO.Pipes.PipeDirection]::InOut); ",
            "try {{ $pipe.Connect(30000); $child=New-Object Diagnostics.Process; $child.StartInfo=$psi; [void]$child.Start(); ",
            "$stderr=$child.StandardError.ReadToEndAsync(); $toChild=$pipe.CopyToAsync($child.StandardInput.BaseStream); ",
            "$fromChild=$child.StandardOutput.BaseStream.CopyToAsync($pipe); $toChild.Wait(); ",
            "$child.StandardInput.Close(); $fromChild.Wait(); ",
            "}} finally {{ $pipe.Dispose(); try{{$toChild.Wait(1000)}}catch{{}} }}; ",
            "$child.WaitForExit(); $stderr.Wait(); exit $child.ExitCode"
        ), helper = helper, state = state, pipe = pipe, mode = if super_screen { "super" } else { "lease" }, width = width, height = height, hz = hz);
        let powershell = system_root()?.join("System32/WindowsPowerShell/v1.0/powershell.exe");
        spawn_elevated(
            &powershell,
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-EncodedCommand".into(),
                encode_powershell(&script).into(),
            ],
        )
    }
    pub(in crate::assembly) fn recover_topology(&self) -> Result<(), EngineError> {
        let restore = self.private.join("restore.bin");
        if !restore.exists() {
            return Ok(());
        }
        let helper = self.verified_helper()?;
        let helper = ps_string(&helper)?;
        let state = ps_string(&restore.parent().unwrap_or(&self.private))?;
        let script = format!(concat!(
            "$ErrorActionPreference='Stop'; $exe={helper}; $state={state}; $deadline=(Get-Date).AddSeconds(30); ",
            "do {{ & $exe 'recover' $state; $code=$LASTEXITCODE; ",
            "if($code -eq 0 -and !(Test-Path -LiteralPath (Join-Path $state 'restore.bin'))){{exit 0}}; ",
            "Start-Sleep -Milliseconds 100 }} while((Get-Date) -lt $deadline); exit $code"
        ), helper = helper, state = state);
        let powershell = system_root()?.join("System32/WindowsPowerShell/v1.0/powershell.exe");
        let result = elevated(
            &powershell,
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-EncodedCommand".into(),
                encode_powershell(&script).into(),
            ],
        )?;
        if result == 0 && !restore.exists() {
            Ok(())
        } else {
            Err(failure(
                MediaErrorCode::Busy,
                "副屏恢复仍未完成，保留恢复 owner",
            ))
        }
    }
    pub(in crate::assembly) fn verify_driver_package(&self) -> Result<(), EngineError> {
        let root = self
            .driver
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Unsupported, "固定副屏驱动目录缺失"))?;
        let inf = root
            .join("MttVDD.inf")
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Unsupported, "官方副屏 INF 文件缺失"))?;
        let dll = root
            .join("MttVDD.dll")
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Unsupported, "官方副屏 DLL 文件缺失"))?;
        let cat = root
            .join("mttvdd.cat")
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Unsupported, "官方副屏 CAT 文件缺失"))?;
        if [&inf, &dll, &cat].iter().any(|p| !p.starts_with(&root)) {
            return Err(failure(
                MediaErrorCode::Unauthorized,
                "副屏驱动成员路径逸出固定包目录",
            ));
        }
        verify_hash(&inf, INF_SHA256)?;
        verify_hash(&dll, DLL_SHA256)?;
        verify_hash(&cat, CAT_SHA256)?;
        verify_signature(&cat, Some(SIGNER_SHA256))
    }
    pub(in crate::assembly) fn install_driver(&self, confirmed: bool) -> Result<(), EngineError> {
        if !confirmed {
            return Err(failure(
                MediaErrorCode::PermissionRequired,
                "请先在 Windows 设置中明确确认管理员安装",
            ));
        }
        self.verify_driver()?;
        let inf = self
            .driver
            .join("MttVDD.inf")
            .canonicalize()
            .map_err(|_| failure(MediaErrorCode::Unsupported, "官方副屏 INF 文件缺失"))?;
        let script = install_script(&self.driver, &inf)?;
        let powershell = system_root()?.join("System32/WindowsPowerShell/v1.0/powershell.exe");
        let result = elevated(
            &powershell,
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-EncodedCommand".into(),
                encode_powershell(&script).into(),
            ],
        )?;
        if result == 0 {
            std::fs::write(self.private.join("driver-ready"), INF_SHA256)
                .map_err(|_| failure(MediaErrorCode::Io, "无法保存虚拟显示驱动的安装状态"))?;
            Ok(())
        } else {
            Err(failure(
                MediaErrorCode::Io,
                "Windows 拒绝安装固定签名的副屏驱动包",
            ))
        }
    }

    pub(in crate::assembly) fn uninstall_driver(&self, confirmed: bool) -> Result<(), EngineError> {
        if !confirmed {
            return Err(failure(
                MediaErrorCode::PermissionRequired,
                "请先在 Windows 设置中明确确认管理员卸载",
            ));
        }
        self.verify_driver()?;
        let script = format!(concat!(
            "$ErrorActionPreference='Stop'; ",
            "$items=@(Get-WindowsDriver -Online -All | Where-Object {{ [IO.Path]::GetFileName($_.OriginalFileName) -ieq 'MttVDD.inf' }}); ",
            "if($items.Count -ne 1){{exit 51}}; ",
            "$inf=(Get-FileHash -LiteralPath $items[0].OriginalFileName -Algorithm SHA256).Hash.ToLowerInvariant(); ",
            "if($inf -ne '{INF_SHA256}'){{exit 52}}; ",
            "$dll=Join-Path $env:SystemRoot 'System32/drivers/UMDF/MttVDD.dll'; ",
            "if(!(Test-Path -LiteralPath $dll)){{exit 53}}; ",
            "$hash=(Get-FileHash -LiteralPath $dll -Algorithm SHA256).Hash.ToLowerInvariant(); ",
            "if($hash -ne '{DLL_SHA256}'){{exit 54}}; ",
            "$pnputil=Join-Path $env:SystemRoot 'System32/pnputil.exe'; ",
            "$p=Start-Process -FilePath $pnputil -ArgumentList @('/delete-driver',$items[0].Driver) -Wait -PassThru -NoNewWindow; ",
            "if($p.ExitCode -ne 0){{exit $p.ExitCode}}; ",
            "$left=@(Get-WindowsDriver -Online -All | Where-Object {{ $_.Driver -eq $items[0].Driver }}); ",
            "if($left.Count){{exit 55}}; exit 0"
        ), INF_SHA256 = INF_SHA256, DLL_SHA256 = DLL_SHA256);
        let powershell = system_root()?.join("System32/WindowsPowerShell/v1.0/powershell.exe");
        let result = elevated(
            &powershell,
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-Command".into(),
                script.into(),
            ],
        )?;
        if result == 0 {
            let _ = std::fs::remove_file(self.private.join("driver-ready"));
            Ok(())
        } else {
            Err(failure(
                MediaErrorCode::Io,
                "没有找到唯一匹配的签名驱动包，或 Windows 拒绝卸载；保留现有设备和包",
            ))
        }
    }

    pub(in crate::assembly) fn driver_is_ready(&self) -> bool {
        is_elevated()
            && self.helper.is_file()
            && self.asset_root.join("asset-hashes.json").is_file()
            && self.driver.is_dir()
            && std::fs::read_to_string(self.private.join("driver-ready"))
                .is_ok_and(|inf| inf == INF_SHA256)
    }
}

pub(super) fn verify_hash(path: &Path, expected: &str) -> Result<(), EngineError> {
    let path = path
        .canonicalize()
        .map_err(|_| failure(MediaErrorCode::Io, "副屏驱动包文件缺失"))?;
    run_integrity(&path, expected, None, false)
}
pub(super) fn verify_signature(
    path: &Path,
    signer_sha256: Option<&str>,
) -> Result<(), EngineError> {
    let path = path
        .canonicalize()
        .map_err(|_| failure(MediaErrorCode::Io, "副屏签名文件缺失"))?;
    run_integrity(&path, "", signer_sha256, true)
}
fn run_integrity(
    path: &Path,
    expected: &str,
    signer: Option<&str>,
    require_signature: bool,
) -> Result<(), EngineError> {
    const SCRIPT: &str = concat!(
        "$ErrorActionPreference='Stop'; $p=$env:OREACH_VERIFY_PATH; ",
        "if($env:OREACH_EXPECTED_HASH){$actual=(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant(); ",
        "if($actual -ne $env:OREACH_EXPECTED_HASH){exit 41}}; ",
        "if($env:OREACH_REQUIRE_SIGNATURE -eq '1'){ $sig=Get-AuthenticodeSignature -LiteralPath $p; ",
        "if($sig.Status -ne 'Valid' -or $null -eq $sig.SignerCertificate){exit 42}; ",
        "if($env:OREACH_EXPECTED_SIGNER){$sha=New-Object Security.Cryptography.SHA256Managed; ",
        "$actual=([BitConverter]::ToString($sha.ComputeHash($sig.SignerCertificate.RawData))).Replace('-','').ToLowerInvariant(); ",
        "$sha.Dispose(); if($actual -ne $env:OREACH_EXPECTED_SIGNER){exit 43}}}; exit 0"
    );
    let powershell = system_root()?.join("System32/WindowsPowerShell/v1.0/powershell.exe");
    let output = Command::new(powershell)
        .args([
            "-NoProfile",
            "-NonInteractive",
            "-WindowStyle",
            "Hidden",
            "-Command",
            SCRIPT,
        ])
        .env("OREACH_VERIFY_PATH", path)
        .env("OREACH_EXPECTED_HASH", expected)
        .env(
            "OREACH_REQUIRE_SIGNATURE",
            if require_signature { "1" } else { "0" },
        )
        .env("OREACH_EXPECTED_SIGNER", signer.unwrap_or_default())
        .creation_flags(0x08000000)
        .output()
        .map_err(|_| {
            failure(
                MediaErrorCode::Io,
                "无法核验随包副屏文件的 SHA-256 或 Authenticode 签名",
            )
        })?;
    if output.status.success() {
        Ok(())
    } else {
        Err(failure(
            MediaErrorCode::Unauthorized,
            "副屏文件 hash、Windows 信任签名或签名者不符合固定包清单",
        ))
    }
}

fn install_script(driver: &Path, inf: &Path) -> Result<String, EngineError> {
    let driver = driver
        .canonicalize()
        .map_err(|_| failure(MediaErrorCode::Unsupported, "官方副屏驱动目录缺失"))?;
    let inf = inf
        .canonicalize()
        .map_err(|_| failure(MediaErrorCode::Unsupported, "官方副屏 INF 文件缺失"))?;
    if !inf.starts_with(&driver) {
        return Err(failure(
            MediaErrorCode::Unauthorized,
            "副屏 INF 路径逸出固定驱动包",
        ));
    }
    let driver = ps_string(&driver)?;
    let inf = ps_string(&inf)?;
    Ok(format!(concat!(
        "$ErrorActionPreference='Stop'; $root={driver}; $inf={inf}; ",
        "$members=@(@('MttVDD.inf','{INF_SHA256}'),@('MttVDD.dll','{DLL_SHA256}'),@('mttvdd.cat','{CAT_SHA256}')); ",
        "foreach($m in $members){{ $p=Join-Path $root $m[0]; if(!(Test-Path -LiteralPath $p)){{exit 41}}; ",
        "$h=(Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLowerInvariant(); if($h -ne $m[1]){{exit 42}} }}; ",
        "$cat=Get-AuthenticodeSignature -LiteralPath (Join-Path $root 'mttvdd.cat'); ",
        "if($cat.Status -ne 'Valid' -or $null -eq $cat.SignerCertificate){{exit 43}}; ",
        "$sha=New-Object Security.Cryptography.SHA256Managed; $signer=([BitConverter]::ToString($sha.ComputeHash($cat.SignerCertificate.RawData))).Replace('-','').ToLowerInvariant(); $sha.Dispose(); ",
        "if($signer -ne '{SIGNER_SHA256}'){{exit 44}}; ",
        "$pnputil=Join-Path $env:SystemRoot 'System32/pnputil.exe'; ",
        "& $pnputil '/add-driver' $inf '/install'; exit $LASTEXITCODE"
    ), driver = driver, inf = inf, INF_SHA256 = INF_SHA256, DLL_SHA256 = DLL_SHA256,
        CAT_SHA256 = CAT_SHA256, SIGNER_SHA256 = SIGNER_SHA256))
}
fn ps_string(path: &Path) -> Result<String, EngineError> {
    path.to_str()
        .map(|v| format!("'{}'", v.replace('\'', "''")))
        .ok_or_else(|| failure(MediaErrorCode::InvalidInput, "副屏安装路径必须是 Unicode"))
}
fn encode_powershell(script: &str) -> String {
    let bytes = script
        .encode_utf16()
        .flat_map(u16::to_le_bytes)
        .collect::<Vec<_>>();
    STANDARD.encode(bytes)
}
fn system_root() -> Result<PathBuf, EngineError> {
    std::env::var_os("SystemRoot")
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
        .ok_or_else(|| failure(MediaErrorCode::Io, "Windows 系统目录不可用"))
}
fn wide(value: impl AsRef<std::ffi::OsStr>) -> Vec<u16> {
    value.as_ref().encode_wide().chain(Some(0)).collect()
}
fn quote(value: &std::ffi::OsStr) -> Result<String, EngineError> {
    let text = value
        .to_str()
        .ok_or_else(|| failure(MediaErrorCode::InvalidInput, "管理员参数必须是 Unicode"))?;
    let mut result = String::from("\"");
    let mut slashes = 0;
    for ch in text.chars() {
        if ch == '\\' {
            slashes += 1;
            continue;
        }
        if ch == '"' {
            result.push_str(&"\\".repeat(slashes * 2 + 1));
            result.push(ch);
        } else {
            result.push_str(&"\\".repeat(slashes));
            result.push(ch);
        }
        slashes = 0;
    }
    result.push_str(&"\\".repeat(slashes * 2));
    result.push('"');
    Ok(result)
}
fn elevated(file: &Path, args: &[std::ffi::OsString]) -> Result<u32, EngineError> {
    let mut child = spawn_elevated(file, args)?;
    loop {
        if let Some(code) = child.try_wait()? {
            return Ok(code);
        }
        std::thread::sleep(std::time::Duration::from_millis(25));
    }
}
fn spawn_elevated(
    file: &Path,
    args: &[std::ffi::OsString],
) -> Result<ElevatedProcess, EngineError> {
    let file = file
        .canonicalize()
        .map_err(|_| failure(MediaErrorCode::Io, "Windows 管理工具缺失"))?;
    let parameters = args
        .iter()
        .map(|arg| quote(arg))
        .collect::<Result<Vec<_>, _>>()?
        .join(" ");
    let verb = wide("runas");
    let file_w = wide(file.as_os_str());
    let params_w = wide(parameters);
    let directory_w = wide(
        file.parent()
            .unwrap_or_else(|| Path::new("C:/Windows/System32")),
    );
    let mut info = ShellExecuteInfoW {
        cb_size: std::mem::size_of::<ShellExecuteInfoW>() as u32,
        mask: 0x00000040,
        hwnd: std::ptr::null_mut(),
        verb: verb.as_ptr(),
        file: file_w.as_ptr(),
        parameters: params_w.as_ptr(),
        directory: directory_w.as_ptr(),
        show: 0,
        instance: std::ptr::null_mut(),
        id_list: std::ptr::null_mut(),
        class: std::ptr::null(),
        class_key: std::ptr::null_mut(),
        hot_key: 0,
        icon: std::ptr::null_mut(),
        process: std::ptr::null_mut(),
    };
    unsafe {
        if ShellExecuteExW(&mut info) == 0 {
            let code = GetLastError();
            return Err(if code == 1223 {
                failure(MediaErrorCode::Cancelled, "你取消了 Windows 管理员操作")
            } else {
                failure(
                    MediaErrorCode::PermissionDenied,
                    "Windows 未启动经确认的管理员操作",
                )
            });
        }
        Ok(ElevatedProcess {
            handle: info.process,
            finished: false,
        })
    }
}
