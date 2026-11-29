# SPDX-License-Identifier: AGPL-3.0-only
param([Parameter(Mandatory)][string]$InputRoot, [Parameter(Mandatory)][string]$HelperRoot, [Parameter(Mandatory)][string]$Output)
. "$PSScriptRoot/cloud.ps1"
$InputRoot = [IO.Path]::GetFullPath($InputRoot)
$Output = [IO.Path]::GetFullPath($Output)
New-Item -ItemType Directory -Force $Output | Out-Null
$result = [ordered]@{state='failed'; install='not_started'; cleanup='not_needed'; error=$null; run_id=$env:GITHUB_RUN_ID}
$ownedInf = $null
try {
    Assert-Cloud -Device
    Copy-Item 'C:\ProgramData\OreachCloud\virtual-display-device.json' "$Output/cloud-device.json"
    if (!(Confirm-SecureBootUEFI)) { throw '验收设备必须保持 Secure Boot 启用。' }
    $boot = & bcdedit.exe /enum '{current}' 2>&1
    if ($LASTEXITCODE -ne 0) { throw '无法核验启动策略。' }
    $boot | Set-Content "$Output/boot-policy.log"
    if ($boot -match '(?im)^\s*(testsigning|nointegritychecks)\s+(Yes|On|1)\s*$') { throw '禁止放宽签名策略。' }
    $existing = @(Get-PnpDevice -PresentOnly | Where-Object { $_.InstanceId -match '(?i)(mttvdd|OreachVdd77)' })
    if ($existing.Count) { throw '专用云端设备已有同款显示器，拒绝影响它们。' }
    # 独立重做输入核验；不相信下载来的“成功”标记。
    Invoke-Checked 'python' @("$PSScriptRoot/inputs.py", '--static', '--package', "$InputRoot/official-driver.zip") "$Output/input-recheck.log"
    if (!(Test-Path "$InputRoot/tools")) {
        Invoke-Checked 'python' @("$PSScriptRoot/toolchain.py", '--output', "$InputRoot/tools") "$Output/tools.log"
    }
    & "$PSScriptRoot/verify-package.ps1" -Root $InputRoot -KitRoot "$InputRoot/tools"
    $before = @(Get-WindowsDriver -Online -All | Where-Object { [IO.Path]::GetFileName($_.OriginalFileName) -ieq 'MttVDD.inf' })
    if ($before.Count) { throw '要求干净云端设备；驱动库已有 MttVDD，拒绝覆盖。' }
    try {
        Invoke-Checked 'pnputil.exe' @('/add-driver', "$InputRoot/official-driver/MttVDD.inf") "$Output/pnputil-add.log"
    } finally {
        $added = @(Get-WindowsDriver -Online -All | Where-Object { [IO.Path]::GetFileName($_.OriginalFileName) -ieq 'MttVDD.inf' })
        if ($added.Count -eq 1) {
            $hash = (Get-FileHash $added[0].OriginalFileName -Algorithm SHA256).Hash.ToLowerInvariant()
            $expected = (Get-Content "$PSScriptRoot/../source-manifest.json" -Raw | ConvertFrom-Json).package.files.'MttVDD.inf'
            if ($hash -eq $expected) { $ownedInf = $added[0].Driver }
        }
    }
    if (!$ownedInf -or $ownedInf -notmatch '^oem\d+\.inf$') { throw '无法确认本次加入的 OEM INF。' }
    $result.install = 'staged_actual_device_binding_test_follows'
    Invoke-Checked 'python' @("$PSScriptRoot/../tests/device_e2e.py", '--helper', "$HelperRoot/oreach-vdd.exe",
        '--pixels', "$HelperRoot/oreach-vdd-pixels.exe", '--output', "$Output/device") "$Output/e2e.log"
    $result.install = 'device_binding_and_pixels_passed'
    $result.state = 'passed'
} catch {
    $result.error = $_.ToString()
    throw
} finally {
    $cleanupError = $null
    if ($ownedInf) {
        try {
            # 仅移除本次新加的已核对驱动包；不使用 /force，不卸载其他设备。
            Invoke-Checked 'pnputil.exe' @('/delete-driver', $ownedInf) "$Output/pnputil-delete.log"
            $remaining = @(Get-WindowsDriver -Online -All | Where-Object { $_.Driver -eq $ownedInf })
            if ($remaining.Count) { throw 'OEM 驱动包仍在库中。' }
            $result.cleanup = 'passed'
        } catch { $result.cleanup='failed'; $result.state='failed'; $cleanupError=$_.ToString() }
    }
    $result['cleanup_error'] = $cleanupError
    if (Test-Path "$env:windir/inf/setupapi.dev.log") { Copy-Item "$env:windir/inf/setupapi.dev.log" "$Output/setupapi.dev.log" }
    Get-WinEvent -FilterHashtable @{LogName='System'; StartTime=(Get-Date).AddMinutes(-30)} -ErrorAction SilentlyContinue |
        Where-Object { $_.ProviderName -match 'Kernel-PnP|DriverFrameworks|Display' } |
        Select-Object TimeCreated, Id, ProviderName, LevelDisplayName, Message | ConvertTo-Json -Depth 4 | Set-Content "$Output/system-events.json"
    $result | ConvertTo-Json -Depth 8 | Set-Content "$Output/install-status.json" -Encoding utf8
    if ($cleanupError) { throw $cleanupError }
}
