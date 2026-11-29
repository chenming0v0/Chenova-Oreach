# SPDX-License-Identifier: AGPL-3.0-or-later
# 下载 Sunshine 官方 Windows MSI，用 lessmsi 解包为便携目录，供 jpackage 打入 MSI。
param(
    [string]$Version = "v2026.914.233613",
    [string]$LessMsiVersion = "v2.12.9",
    [string]$Dest = "app/desktopApp/resources/common/sunshine",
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
Copy-Item (Join-Path $source "sunshine.exe") $destDir
foreach ($name in @("zlib1.dll", "assets", "tools", "scripts")) {
    $path = Join-Path $source $name
    if (Test-Path $path) {
        Copy-Item $path $destDir -Recurse
    }
}

$size = (Get-ChildItem $destDir -Recurse -File | Measure-Object -Property Length -Sum).Sum
Write-Host ("Sunshine 便携目录就绪: {0} ({1:N1} MB)" -f $destDir, ($size / 1MB))
