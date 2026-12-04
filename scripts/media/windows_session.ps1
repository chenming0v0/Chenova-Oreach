# SPDX-License-Identifier: AGPL-3.0-only
# 仅采集云端当前会话事实；设备存在不能替代后续画面/音频/OS输入验收。
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true' -or $env:COMPUTERNAME.ToLowerInvariant() -eq 'hei1491') {
    throw '仅允许真正GitHub云端会话探测'
}
New-Item -ItemType Directory -Force build/media-hosted-session | Out-Null
Add-Type -AssemblyName System.Windows.Forms
$report = [ordered]@{
    computer = $env:COMPUTERNAME
    runner_environment = $env:RUNNER_ENVIRONMENT
    session_id = (Get-Process -Id $PID).SessionId
    user_interactive = [Environment]::UserInteractive
    screens = @([System.Windows.Forms.Screen]::AllScreens | ForEach-Object {
        @{ name = $_.DeviceName; width = $_.Bounds.Width; height = $_.Bounds.Height; primary = $_.Primary }
    })
    sound_devices = @(Get-CimInstance Win32_SoundDevice | Select-Object Name, Status, ConfigManagerErrorCode)
    audio_services = @(Get-Service Audiosrv, AudioEndpointBuilder | Select-Object Name, Status)
    media_e2e = 'not-run'
}
$report | ConvertTo-Json -Depth 6 | Set-Content -Encoding utf8 build/media-hosted-session/windows-session.json
$report | ConvertTo-Json -Depth 6
