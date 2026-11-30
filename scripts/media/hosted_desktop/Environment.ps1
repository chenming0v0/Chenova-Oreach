# SPDX-License-Identifier: AGPL-3.0-only
function Save-AudioEnvironment([string]$Evidence, [string]$Phase) {
    Assert-HostedAudioEnvironment
    $services = @(Get-CimInstance Win32_Service -Filter "Name='AudioEndpointBuilder' OR Name='Audiosrv'" |
        Select-Object Name, State, StartMode, ExitCode, ProcessId)
    $devices = @(Get-CimInstance Win32_PnPEntity -Filter "PNPClass='MEDIA' OR PNPClass='AudioEndpoint'" |
        Select-Object Name, PNPDeviceID, Status, ConfigManagerErrorCode, Service)
    $deviceIds = @($devices | ForEach-Object {
        $property = $_.PSObject.Properties['PNPDeviceID']
        if ($property -and $property.Value) { $property.Value }
    })
    $drivers = if ($deviceIds.Count) {
        @(Get-CimInstance Win32_PnPSignedDriver | Where-Object { $deviceIds -contains $_.DeviceID } |
            Select-Object DeviceName, DeviceID, DriverVersion, DriverProviderName, IsSigned, Signer, InfName)
    } else { @() }
    $pending = Get-ItemProperty -LiteralPath 'HKLM:\SYSTEM\CurrentControlSet\Control\Session Manager' `
        -Name PendingFileRenameOperations -ErrorAction SilentlyContinue
    $rename = @()
    if ($pending) { $rename = @($pending.PendingFileRenameOperations) }
    $reboot = [ordered]@{
        component_servicing = Test-Path 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Component Based Servicing\RebootPending'
        windows_update = Test-Path 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\WindowsUpdate\Auto Update\RebootRequired'
        pending_file_renames = $rename
        cable_problem_codes = @($devices | Where-Object { $_.Name -match 'VB-Audio|CABLE' -and $_.ConfigManagerErrorCode -ne 0 })
    }
    $snapshot = [ordered]@{
        identity = Get-RunIdentity; captured_utc = [DateTime]::UtcNow.ToString('o')
        session_id = [Diagnostics.Process]::GetCurrentProcess().SessionId
        user_interactive = [Environment]::UserInteractive
        os_version = [Environment]::OSVersion.VersionString
        image_os = $env:ImageOS; image_version = $env:ImageVersion
        services = $services; devices = $devices; signed_drivers = $drivers; reboot = $reboot
    }
    Write-JsonFile $snapshot (Join-Path $Evidence "environment-$Phase.json")
    return $snapshot
}

function Start-AudioServices {
    Assert-HostedAudioEnvironment
    foreach ($name in @('AudioEndpointBuilder', 'Audiosrv')) {
        Set-Service -Name $name -StartupType Automatic
        Start-Service -Name $name
        (Get-Service -Name $name).WaitForStatus('Running', [TimeSpan]::FromSeconds(30))
    }
}

function Save-DriverDiagnostics([string]$Evidence) {
    Assert-HostedAudioEnvironment
    # 仅保存设备安装及代码完整性日志，不枚举环境变量或凭据。
    $setupLog = Join-Path $env:WINDIR 'INF/setupapi.dev.log'
    if (Test-Path $setupLog) { Copy-Item $setupLog (Join-Path $Evidence 'setupapi.dev.log') }
    foreach ($log in @('Microsoft-Windows-CodeIntegrity/Operational', 'Microsoft-Windows-DeviceSetupManager/Admin')) {
        $name = $log.Replace('/', '-').Replace('Microsoft-Windows-', '')
        try {
            $events = @(Get-WinEvent -FilterHashtable @{LogName=$log; StartTime=$script:AcceptanceStarted} -MaxEvents 100 -ErrorAction Stop |
                ForEach-Object { $_.ToXml() })
            Write-JsonFile $events (Join-Path $Evidence "$name.events.json")
        } catch {
            $_.Exception.Message | Set-Content (Join-Path $Evidence "$name.collection.txt")
        }
    }
}
