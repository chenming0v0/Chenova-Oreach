# SPDX-License-Identifier: AGPL-3.0-only
function Write-CloudEnvironment {
    param([string]$Output)
    $os = Get-CimInstance Win32_OperatingSystem
    $principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
    $proof = [ordered]@{
        runner_environment=$env:RUNNER_ENVIRONMENT; runner_name=$env:RUNNER_NAME
        runner_os=$env:RUNNER_OS; runner_arch=$env:RUNNER_ARCH; machine_name=$env:COMPUTERNAME
        image_os=$env:ImageOS; image_version=$env:ImageVersion
        run_id=$env:GITHUB_RUN_ID; attempt=$env:GITHUB_RUN_ATTEMPT; sha=$env:GITHUB_SHA
        run_url="$env:GITHUB_SERVER_URL/$env:GITHUB_REPOSITORY/actions/runs/$env:GITHUB_RUN_ID"
        os_caption=$os.Caption; os_version=$os.Version; os_build=$os.BuildNumber
        session_id=(Get-Process -Id $PID).SessionId; interactive=[Environment]::UserInteractive
        administrator=$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
        secure_boot=$null; secure_boot_query_error=$null
    }
    # 记录托管镜像原始状态，不更改固件、启动配置或证书存储。
    try { $proof.secure_boot = [bool](Confirm-SecureBootUEFI) }
    catch { $proof.secure_boot_query_error = $_.ToString() }
    $proof | ConvertTo-Json -Depth 6 | Set-Content "$Output/cloud-device.json" -Encoding utf8
}
function Write-DeviceDiagnostics {
    param([string]$Output, [datetime]$Since)
    $errors = @()
    foreach ($name in @('setupapi.dev.log', 'setupapi.app.log')) {
        try { if (Test-Path "$env:windir/inf/$name") { Copy-Item "$env:windir/inf/$name" "$Output/$name" } }
        catch { $errors += "${name}: $_" }
    }
    try {
        @(Get-PnpDevice | Where-Object { $_.InstanceId -match '(?i)(mttvdd|OreachVdd77)' -or $_.Class -eq 'Display' } |
            Select-Object Status, Class, FriendlyName, InstanceId, Problem, ConfigManagerErrorCode) |
            ConvertTo-Json -Depth 6 | Set-Content "$Output/pnp-devices.json"
    } catch { $errors += "pnp: $_" }
    foreach ($log in @('System', 'Microsoft-Windows-CodeIntegrity/Operational', 'Microsoft-Windows-DriverFrameworks-UserMode/Operational')) {
        $name = $log.Replace('/', '-').Replace('Microsoft-Windows-', '')
        try {
            @(Get-WinEvent -FilterHashtable @{LogName=$log; StartTime=$Since} -ErrorAction Stop |
                Select-Object TimeCreated, Id, ProviderName, LevelDisplayName, Message) |
                ConvertTo-Json -Depth 6 | Set-Content "$Output/$name-events.json"
        } catch { $errors += "${log}: $_" }
    }
    try {
        Get-CimInstance -Namespace root/Microsoft/Windows/DeviceGuard -ClassName Win32_DeviceGuard |
            Select-Object VirtualizationBasedSecurityStatus, CodeIntegrityPolicyEnforcementStatus, UsermodeCodeIntegrityPolicyEnforcementStatus, SecurityServicesRunning |
            ConvertTo-Json -Depth 6 | Set-Content "$Output/device-guard.json"
    } catch { $errors += "device_guard: $_" }
    ConvertTo-Json -InputObject @($errors) | Set-Content "$Output/diagnostic-query-errors.json"
}
