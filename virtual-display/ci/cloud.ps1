# SPDX-License-Identifier: AGPL-3.0-only
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
function Assert-Cloud {
    param([switch]$Device)
    if ($env:GITHUB_ACTIONS -ne 'true' -or !$env:GITHUB_RUN_ID -or $env:COMPUTERNAME -ieq 'hei1491') {
        throw '必须在真正 GitHub 云端运行，禁止本机运行。'
    }
    if ($Device) {
        if ($env:OREACH_CLOUD_DEVICE -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'self-hosted') {
            throw '缺少管理员维护的云端设备环境标记。'
        }
        if (!(Test-Path 'C:\ProgramData\OreachCloud\virtual-display-device.json')) {
            throw '缺少云端设备配置证明。'
        }
        $proof = Get-Content 'C:\ProgramData\OreachCloud\virtual-display-device.json' -Raw | ConvertFrom-Json
        if (!$proof.cloud_resource_id -or !$proof.provider -or $proof.machine_name -ine $env:COMPUTERNAME) { throw '云端设备身份不匹配。' }
        $principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
        if (!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw '真实安装验收需要管理员。' }
        if (![Environment]::UserInteractive) { throw '缺少交互式云端桌面。' }
    }
}
function Invoke-Checked {
    param([string]$Program, [string[]]$Arguments, [string]$Log)
    & $Program @Arguments 2>&1 | Tee-Object -FilePath $Log
    if ($LASTEXITCODE -ne 0) { throw "$Program failed: $LASTEXITCODE; log=$Log" }
}
function Get-KitTool {
    param([string]$Name, [string]$Root)
    $tool = Get-ChildItem $Root -Recurse -Filter $Name | Where-Object { $_.FullName -match '[\\/]x64[\\/]' } | Sort-Object FullName | Select-Object -First 1
    if (!$tool) { throw "WDK tool missing: $Name" }
    return $tool.FullName
}
