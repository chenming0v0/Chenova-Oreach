# SPDX-License-Identifier: AGPL-3.0-or-later
# 下载 Sunshine 官方 Windows MSI，用 lessmsi 解包为便携目录，供 jpackage 打入 MSI。
param(
    [string]$Version = "v2026.914.233613",
    [string]$LessMsiVersion = "v2.12.9",
    [string]$Dest = "app/desktopApp/resources/common/host-core",
    [string]$Cache = ".cache/sunshine"
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$cacheDir = Join-Path $root $Cache
$destDir = Join-Path $root $Dest
New-Item -ItemType Directory -Force -Path $cacheDir | Out-Null

$msi = Join-Path $cacheDir "Sunshine-Windows-$Version.msi"
if (-not (Test-Path $msi)) {
    $url = "https://github.com/LizardByte/Sunshine/releases/download/$Version/Sunshine-Windows-AMD64-installer.msi"
    Write-Host "下载 Sunshine: $url"
    Invoke-WebRequest -Uri $url -OutFile $msi
}

$lessmsiDir = Join-Path $cacheDir "lessmsi"
$lessmsi = Join-Path $lessmsiDir "lessmsi.exe"
if (-not (Test-Path (Join-Path $lessmsiDir "lessmsi.core.dll"))) {
    $zip = Join-Path $cacheDir "lessmsi.zip"
    $lessMsiUrl = "https://github.com/activescott/lessmsi/releases/download/$LessMsiVersion/lessmsi-$LessMsiVersion.zip"
    Invoke-WebRequest -Uri $lessMsiUrl -OutFile $zip
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $lessmsiDir
    Expand-Archive -Path $zip -DestinationPath $lessmsiDir -Force
}

$extract = Join-Path $cacheDir "extract"
$msiStem = [System.IO.Path]::GetFileNameWithoutExtension($msi)
$source = Join-Path $extract "$msiStem\SourceDir\PFiles64\Sunshine"
if (-not (Test-Path (Join-Path $source "sunshine.exe"))) {
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $extract
    New-Item -ItemType Directory -Force -Path $extract | Out-Null
    Push-Location $extract
    try {
        & $lessmsi x $msi | Out-Null
    }
    finally {
        Pop-Location
    }
}

if (-not (Test-Path (Join-Path $source "sunshine.exe"))) {
    throw "Sunshine 解包失败：$source 缺少 sunshine.exe"
}

if (Test-Path $destDir) {
    Remove-Item -Recurse -Force $destDir
}
New-Item -ItemType Directory -Force -Path $destDir | Out-Null
Copy-Item (Join-Path $source "sunshine.exe") (Join-Path $destDir "mofo-host-core.exe")
foreach ($name in @("zlib1.dll", "assets", "tools")) {
    $path = Join-Path $source $name
    if (Test-Path $path) {
        Copy-Item $path $destDir -Recurse
    }
}

# 去掉第三方 Web UI 静态前端与安装/服务脚本，只保留内部 API 与编码资产。
$web = Join-Path $destDir "assets/web"
if (Test-Path $web) {
    Remove-Item -Recurse -Force $web
}
$scripts = Join-Path $destDir "scripts"
if (Test-Path $scripts) {
    Remove-Item -Recurse -Force $scripts
}
$service = Join-Path $destDir "tools/sunshinesvc.exe"
if (Test-Path $service) {
    Remove-Item -Force $service
}

# GPLv3 合规：随包保留上游许可证与来源说明。
$licenseUrl = "https://raw.githubusercontent.com/LizardByte/Sunshine/$Version/LICENSE"
$noticeUrl = "https://raw.githubusercontent.com/LizardByte/Sunshine/$Version/NOTICE"
Invoke-WebRequest -Uri $licenseUrl -OutFile (Join-Path $destDir "LICENSE-Sunshine.txt")
Invoke-WebRequest -Uri $noticeUrl -OutFile (Join-Path $destDir "NOTICE-Sunshine.txt")
@"
MoFo 宿主核心基于 LizardByte/Sunshine $Version 二改：
- 重命名可执行文件、去除托盘与第三方 Web UI 静态前端；
- 仅保留本机配对的内部 API，由 MoFo 应用管理生命周期。
许可证：GPL-3.0（见 LICENSE-Sunshine.txt / NOTICE-Sunshine.txt）。
"@ | Set-Content -Path (Join-Path $destDir "HOST-CORE-SOURCE.md") -Encoding UTF8

$size = (Get-ChildItem $destDir -Recurse -File | Measure-Object -Property Length -Sum).Sum
Write-Host ("宿主核心目录就绪: {0} ({1:N1} MB)" -f $destDir, ($size / 1MB))
