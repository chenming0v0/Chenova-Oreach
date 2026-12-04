# SPDX-License-Identifier: AGPL-3.0-only
param(
    [Parameter(Mandatory = $true)][string]$ImageRoot,
    [Parameter(Mandatory = $true)][string]$Dist
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if ($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or $env:COMPUTERNAME -ieq 'hei1491') {
    throw '安装和应用测试只允许真正 GitHub hosted 云端'
}
$ImageRoot = (Resolve-Path -LiteralPath $ImageRoot).Path
$Dist = (Resolve-Path -LiteralPath $Dist).Path
$checks = Join-Path $Dist 'checks'
New-Item -ItemType Directory -Path $checks -Force | Out-Null
$testRoot = Join-Path $env:RUNNER_TEMP ('oreach-windows-' + [guid]::NewGuid())
New-Item -ItemType Directory -Path $testRoot | Out-Null

function Invoke-Launcher([string]$Root, [string]$Mode, [string]$Name, [string]$ExpectedError = '') {
    $output = Join-Path $checks $Name
    $data = Join-Path $testRoot ('data-' + [guid]::NewGuid())
    if (Test-Path -LiteralPath $output) { throw "诊断输出已存在：$output" }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = Join-Path $Root 'ChenovaOreachControl2.exe'
    $start.WorkingDirectory = $testRoot
    $start.UseShellExecute = $false
    $start.Environment['PATH'] = "$env:SystemRoot\System32;$env:SystemRoot"
    $start.Environment.Remove('JAVA_HOME') | Out-Null
    foreach ($variable in @('JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS')) {
        $start.Environment.Remove($variable) | Out-Null
    }
    foreach ($value in @($Mode, '--output', $output, '--data-dir', $data)) {
        $start.ArgumentList.Add($value)
    }
    $process = [Diagnostics.Process]::Start($start)
    try {
        if (!$process.WaitForExit(120000)) {
            $process.Kill($true)
            throw "诊断超时：$Name"
        }
        $code = $process.ExitCode
    } finally { $process.Dispose() }
    if (!(Test-Path -LiteralPath $output)) { throw "诊断没有生成报告：$Name，退出码 $code" }
    $result = Get-Content -LiteralPath $output -Raw | ConvertFrom-Json
    if ($ExpectedError) {
        if ($code -eq 0 -or $result.ok -ne $false -or $result.error -notmatch $ExpectedError) {
            throw "缺库必须以明确错误和非零状态退出：$Name"
        }
        return
    }
    if ($code -ne 0) { throw "诊断失败：$Name，退出码 $code" }
    if ($Mode -eq '--ui-smoke-test' -and $result.status -eq 'skipped' -and $result.reason -eq 'headless') {
        Write-Warning 'Runner 无图形环境，UI 截图验收已明确记录为 skipped。'
        return
    }
    if ($result.ok -ne $true) { throw "诊断未通过：$Name" }
    if ($Mode -eq '--self-test' -and $result.mediaPlatformConfigured -ne $true) {
        throw "应用媒体初始化未通过：$Name"
    }
    $actualRuntime = [IO.Path]::GetFullPath($result.javaHome).TrimEnd('\')
    $expectedRuntime = [IO.Path]::GetFullPath((Join-Path $Root 'runtime')).TrimEnd('\')
    if ($actualRuntime -ine $expectedRuntime) { throw '运行时不是随包 JRE' }
    $dll = [IO.Path]::GetFullPath($result.nativeLibrary)
    if (!$dll.StartsWith($Root.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw '引擎未从当前发行镜像加载'
    }
}

function Assert-Runtime([string]$Root) {
    # 启动器按自身路径定位运行时；先确认jlink运行时完整，重定位失败时能区分缺文件与路径解析。
    foreach ($name in @('runtime\bin\java.dll', 'runtime\bin\server\jvm.dll')) {
        if (!(Test-Path -LiteralPath (Join-Path $Root $name))) { throw "运行时缺少 $name：$Root" }
    }
}

python -B scripts/release_media/windows_load.py --resources (Join-Path $ImageRoot 'app/resources') --output (Join-Path $checks 'image-media-load.json')
if ($LASTEXITCODE) { throw '最终安装目录原生媒体加载失败' }
python -B scripts/windows-verify.py image $ImageRoot
if ($LASTEXITCODE) { throw '原始镜像媒体材料校验失败' }
Assert-Runtime $ImageRoot
Invoke-Launcher $ImageRoot '--self-test' 'image-self-test.json'
$portable = Join-Path $Dist 'Chenova-Oreach-v0.1.0-control2.1-windows-x64-portable.zip'
# 英文Runner的ANSI代码页无法表示中文，启动器会找不到jvm；这里改用该代码页可表示的非ASCII路径，
# 中文安装路径需在中文系统上单独验收。
$relocated = Join-Path $testRoot 'Oreach Relocated Ågård (portable)'
Expand-Archive -LiteralPath $portable -DestinationPath $relocated
$portableRoot = Join-Path $relocated 'ChenovaOreachControl2'
python -B scripts/release_media/windows_load.py --resources (Join-Path $portableRoot 'app/resources') --output (Join-Path $checks 'portable-media-load.json')
if ($LASTEXITCODE) { throw '最终安装目录原生媒体加载失败' }
python -B scripts/windows-verify.py image $portableRoot
if ($LASTEXITCODE) { throw '重定位镜像媒体材料校验失败' }
Assert-Runtime $portableRoot
Invoke-Launcher $portableRoot '--self-test' 'portable-self-test.json'
Invoke-Launcher $portableRoot '--ui-smoke-test' 'ui-smoke.json'
$dlls = @(Get-ChildItem -LiteralPath $portableRoot -Recurse -File -Filter 'oreach_engine.dll')
if ($dlls.Count -ne 1) { throw '便携包应含唯一引擎 DLL' }
$dll = $dlls[0].FullName
$hidden = "$dll.disabled"
Move-Item -LiteralPath $dll -Destination $hidden
try {
    Invoke-Launcher $portableRoot '--self-test' 'missing-dll.json' '缺少引擎文件'
} finally {
    Move-Item -LiteralPath $hidden -Destination $dll
}

# 直接从新启动的应用验证传递依赖缺失，避免预加载或 PATH 掩盖加载缺陷。
$dependency = Join-Path $portableRoot 'app/resources/native/SDL2.dll'
Move-Item -LiteralPath $dependency -Destination "$dependency.disabled"
try {
    Invoke-Launcher $portableRoot '--self-test' 'missing-media-dependency.json' 'Windows 媒体 DLL 加载失败'
} finally {
    Move-Item -LiteralPath "$dependency.disabled" -Destination $dependency
}
Invoke-Launcher $portableRoot '--self-test' 'restored-media-dependency.json'

$installer = Join-Path $Dist 'Chenova-Oreach-v0.1.0-control2.1-windows-x64-setup.exe'
if (!(Test-Path -LiteralPath $installer)) {
    Write-Warning '预览构建没有 EXE 安装器；安装态验收只由正式构建执行。'
    return
}
$withVirtualDisplay = Test-Path -LiteralPath (Join-Path $ImageRoot 'app/resources/media/virtual-display/asset-hashes.json')
$vddRegistry = 'HKLM:\SOFTWARE\Chenova\Oreach\VirtualDisplay'
$installRoot = if ($withVirtualDisplay) { Join-Path $env:ProgramFiles 'ChenovaOreachControl2' } else { Join-Path $testRoot 'Installed Oreach' }
if ($withVirtualDisplay -and ((Test-Path -LiteralPath $installRoot) -or (Test-Path -LiteralPath $vddRegistry))) {
    throw '虚拟显示安装验收需要干净的整机安装目录'
}
$installLog = Join-Path $checks 'install.log'
$uninstallLog = Join-Path $checks 'uninstall.log'
function Invoke-Installer([string]$Arguments) {
    $process = Start-Process -FilePath $installer -ArgumentList $Arguments -PassThru
    try {
        if (!$process.WaitForExit(180000)) {
            $process.Kill($true)
            throw '安装器超时'
        }
        if ($process.ExitCode -notin @(0, 3010)) { throw "安装器失败：$($process.ExitCode)" }
        return $process.ExitCode
    } finally { $process.Dispose() }
}

# 参数依据 OpenJDK 21 的 WindowsHelper.createExePackageHandlers。
$installArgs = "/qn /norestart /L*v `"$installLog`""
if (!$withVirtualDisplay) { $installArgs += " INSTALLDIR=`"$installRoot`"" }
$installCode = Invoke-Installer $installArgs
$uninstallCode = $null
try {
    if (!(Test-Path -LiteralPath (Join-Path $installRoot 'ChenovaOreachControl2.exe'))) {
        throw "EXE 没有安装到指定位置：$installRoot"
    }
    python -B scripts/release_media/windows_load.py --resources (Join-Path $installRoot 'app/resources') --output (Join-Path $checks 'installed-media-load.json')
    if ($LASTEXITCODE) { throw '最终安装目录原生媒体加载失败' }
    python -B scripts/windows-verify.py image $installRoot
    if ($LASTEXITCODE) { throw '安装后的媒体材料校验失败' }
    Invoke-Launcher $installRoot '--self-test' 'installed-self-test.json'
    if ($withVirtualDisplay) {
        $provision = Get-ItemPropertyValue -LiteralPath $vddRegistry -Name InstallRoot
        if ($provision.TrimEnd('\') -ine $installRoot) { throw '安装器没有登记虚拟显示组件' }
        $source = Join-Path $installRoot 'app/resources/media/virtual-display/official-driver/MttVDD.inf'
        $expected = (Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash
        $drivers = @(Get-WindowsDriver -Online -All | Where-Object { [IO.Path]::GetFileName($_.OriginalFileName) -ieq 'MttVDD.inf' })
        if (!($drivers | Where-Object { (Get-FileHash -LiteralPath $_.OriginalFileName -Algorithm SHA256).Hash -eq $expected })) {
            throw '固定的虚拟显示驱动没有预装到 Windows 驱动库'
        }
        $test = Get-Content -LiteralPath (Join-Path $checks 'installed-self-test.json') -Raw | ConvertFrom-Json
        if ($test.superScreenReady -ne $true) { throw '客户端启动时没有准备好超级屏' }
    }
} finally {
    $uninstallCode = Invoke-Installer "uninstall /qn /norestart /L*v `"$uninstallLog`""
}
if (Test-Path -LiteralPath (Join-Path $installRoot 'ChenovaOreachControl2.exe')) { throw '卸载后启动器仍存在' }
if ($withVirtualDisplay -and (Get-ItemPropertyValue -LiteralPath $vddRegistry -Name InstallRoot -ErrorAction SilentlyContinue)) {
    throw '卸载后仍登记虚拟显示组件'
}
@{
    installed = $true
    uninstalled = $true
    installExitCode = $installCode
    uninstallExitCode = $uninstallCode
    virtualDisplayProvisioned = $withVirtualDisplay
    signatureStatus = (Get-AuthenticodeSignature -LiteralPath $installer).Status.ToString()
} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $checks 'installer.json') -Encoding utf8
