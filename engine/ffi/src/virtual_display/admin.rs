// SPDX-License-Identifier: AGPL-3.0-only
use super::{failure, Package};
use crate::EngineError;
use base64::{engine::general_purpose::STANDARD, Engine as _};
use oreach_media_api::MediaErrorCode;
use std::{
    ffi::c_void,
    os::windows::{ffi::OsStringExt, process::CommandExt},
    path::{Path, PathBuf},
    process::{Child, Command, Stdio},
    time::{Duration, Instant},
};

const DRIVER_SERIAL: &str = "343920B3420A55BD6D23A4DB";
const DRIVER_ISSUER: &str = "CN=GlobalSign GCC R45 CodeSigning CA 2020, O=GlobalSign nv-sa, C=BE";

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

#[link(name = "kernel32")]
extern "system" {
    fn GetCurrentProcess() -> *mut c_void;
    fn GetSystemWindowsDirectoryW(buffer: *mut u16, size: u32) -> u32;
    fn CloseHandle(handle: *mut c_void) -> i32;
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
    fn RegGetValueW(
        key: *mut c_void,
        subkey: *const u16,
        value: *const u16,
        flags: u32,
        kind: *mut u32,
        data: *mut c_void,
        size: *mut u32,
    ) -> i32;
}

pub(super) struct AdminProcess(Child);
impl AdminProcess {
    pub(super) fn process_id(&self) -> u32 {
        self.0.id()
    }
    pub(super) fn try_wait(&mut self) -> Result<Option<u32>, EngineError> {
        self.0
            .try_wait()
            .map(|status| status.map(|exit| exit.code().unwrap_or(1) as u32))
            .map_err(|_| failure(MediaErrorCode::Io, "无法检查虚拟显示组件的退出状态"))
    }
    pub(super) fn kill(&mut self) -> Result<(), EngineError> {
        if self.try_wait()?.is_none() && self.0.kill().is_err() && self.try_wait()?.is_none() {
            return Err(failure(MediaErrorCode::Io, "无法终止虚拟显示组件"));
        }
        Ok(())
    }
}
impl Drop for AdminProcess {
    fn drop(&mut self) {
        let _ = self.kill();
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
    ) -> Result<AdminProcess, EngineError> {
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
        spawn_inherited(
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
        let result = run_inherited(
            &powershell,
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-EncodedCommand".into(),
                encode_powershell(&script).into(),
            ],
            Duration::from_secs(35),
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
        for (file, size) in [(&inf, 4132), (&dll, 251640), (&cat, 13017)] {
            if file.metadata().ok().map(|m| m.len()) != Some(size) {
                return Err(failure(
                    MediaErrorCode::Unauthorized,
                    "副屏驱动文件大小与固定版本不符",
                ));
            }
        }
        verify_signature(&cat, None)?;
        verify_signature(&dll, None)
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
        let result = run_inherited(
            &powershell,
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-EncodedCommand".into(),
                encode_powershell(&script).into(),
            ],
            Duration::from_secs(120),
        )?;
        if result == 0 {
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
            "if($items[0].Version.ToString() -ne '11.30.4.434'){{exit 52}}; ",
            "$inf=$items[0].OriginalFileName; $cat=Join-Path (Split-Path $inf) 'mttvdd.cat'; ",
            "$sig=Get-AuthenticodeSignature -LiteralPath $cat; ",
            "if($sig.Status -ne 'Valid' -or $sig.SignerCertificate.SerialNumber -ne '{serial}' -or $sig.SignerCertificate.Issuer -ne '{issuer}'){{exit 54}}; ",
            "$pnputil=Join-Path $env:SystemRoot 'System32/pnputil.exe'; ",
            "$p=Start-Process -FilePath $pnputil -ArgumentList @('/delete-driver',$items[0].Driver) -Wait -PassThru -NoNewWindow; ",
            "if($p.ExitCode -ne 0){{exit $p.ExitCode}}; ",
            "$left=@(Get-WindowsDriver -Online -All | Where-Object {{ $_.Driver -eq $items[0].Driver }}); ",
            "if($left.Count){{exit 55}}; exit 0"
        ), serial = DRIVER_SERIAL, issuer = DRIVER_ISSUER);
        let powershell = system_root()?.join("System32/WindowsPowerShell/v1.0/powershell.exe");
        let result = run_inherited(
            &powershell,
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-Command".into(),
                script.into(),
            ],
            Duration::from_secs(120),
        )?;
        if result == 0 {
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
            && self.asset_root.join("signed-assets.json").is_file()
            && self.driver.is_dir()
            && provisioned_install_root()
                .and_then(|root| root.join("app").canonicalize().ok())
                .is_some_and(|root| root == self.install_root)
    }
}

pub(super) fn verify_signature(
    path: &Path,
    helper_certificate: Option<&str>,
) -> Result<(), EngineError> {
    const SCRIPT: &str = concat!(
        "$ErrorActionPreference='Stop'; $sig=Get-AuthenticodeSignature -LiteralPath $env:OREACH_VERIFY_PATH; ",
        "$cert=$sig.SignerCertificate; if($sig.Status -ne 'Valid' -or !$cert){exit 42}; ",
        "if($env:OREACH_HELPER_CERT){if([Convert]::ToBase64String($cert.RawData) -cne $env:OREACH_HELPER_CERT){exit 43}} ",
        "elseif($cert.SerialNumber -ne $env:OREACH_DRIVER_SERIAL -or $cert.Issuer -ne $env:OREACH_DRIVER_ISSUER){exit 44}; exit 0"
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
        .env("OREACH_HELPER_CERT", helper_certificate.unwrap_or_default())
        .env("OREACH_DRIVER_SERIAL", DRIVER_SERIAL)
        .env("OREACH_DRIVER_ISSUER", DRIVER_ISSUER)
        .creation_flags(0x08000000)
        .output()
        .map_err(|_| {
            failure(
                MediaErrorCode::Io,
                "无法核验随包副屏文件的 Authenticode 签名",
            )
        })?;
    if output.status.success() {
        Ok(())
    } else {
        Err(failure(
            MediaErrorCode::Unauthorized,
            "副屏签名或签名者与固定包不符",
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
        "$cat=Get-AuthenticodeSignature -LiteralPath (Join-Path $root 'mttvdd.cat'); ",
        "if($cat.Status -ne 'Valid' -or $cat.SignerCertificate.SerialNumber -ne '{serial}' -or $cat.SignerCertificate.Issuer -ne '{issuer}'){{exit 43}}; ",
        "$pnputil=Join-Path $env:SystemRoot 'System32/pnputil.exe'; ",
        "& $pnputil '/add-driver' $inf '/install'; exit $LASTEXITCODE"
    ), driver = driver, inf = inf, serial = DRIVER_SERIAL, issuer = DRIVER_ISSUER))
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
    let mut buffer = [0u16; 260];
    let length =
        unsafe { GetSystemWindowsDirectoryW(buffer.as_mut_ptr(), buffer.len() as u32) } as usize;
    if length == 0 || length >= buffer.len() {
        return Err(failure(MediaErrorCode::Io, "Windows 系统目录不可用"));
    }
    Ok(PathBuf::from(std::ffi::OsString::from_wide(
        &buffer[..length],
    )))
}

fn wide(value: &str) -> Vec<u16> {
    value.encode_utf16().chain(Some(0)).collect()
}

fn provisioned_install_root() -> Option<PathBuf> {
    const HKEY_LOCAL_MACHINE: *mut c_void = -2147483646isize as *mut c_void;
    const REG_SZ_WOW64: u32 = 0x00010002;
    let key = wide(r"SOFTWARE\Chenova\Oreach\VirtualDisplay");
    let value = wide("InstallRoot");
    let mut buffer = vec![0u16; 32768];
    let mut size = (buffer.len() * std::mem::size_of::<u16>()) as u32;
    let status = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            key.as_ptr(),
            value.as_ptr(),
            REG_SZ_WOW64,
            std::ptr::null_mut(),
            buffer.as_mut_ptr().cast(),
            &mut size,
        )
    };
    if status != 0 {
        return None;
    }
    let end = buffer.iter().position(|value| *value == 0)?;
    let path = PathBuf::from(std::ffi::OsString::from_wide(&buffer[..end]));
    if !path.is_absolute() {
        return None;
    }
    path.canonicalize().ok()
}

fn run_inherited(
    file: &Path,
    args: &[std::ffi::OsString],
    timeout: Duration,
) -> Result<u32, EngineError> {
    let mut child = spawn_inherited(file, args)?;
    let deadline = Instant::now() + timeout;
    while Instant::now() < deadline {
        if let Some(code) = child.try_wait()? {
            return Ok(code);
        }
        std::thread::sleep(Duration::from_millis(25));
    }
    Err(failure(MediaErrorCode::Timeout, "虚拟显示组件操作超时"))
}

fn spawn_inherited(file: &Path, args: &[std::ffi::OsString]) -> Result<AdminProcess, EngineError> {
    // 只继承客户端启动时取得的权限。远控期间绝不打开 Windows 安全桌面。
    if !is_elevated() {
        return Err(failure(
            MediaErrorCode::PermissionRequired,
            "虚拟显示组件须在客户端启动时取得管理员权限",
        ));
    }
    Command::new(file)
        .args(args)
        .creation_flags(0x08000000)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map(AdminProcess)
        .map_err(|_| failure(MediaErrorCode::Io, "无法启动虚拟显示组件"))
}
