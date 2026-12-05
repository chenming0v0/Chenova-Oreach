# SPDX-License-Identifier: AGPL-3.0-only
param([string]$Directory = (Join-Path $env:LOCALAPPDATA 'Chenova/Oreach-Control2/diagnostics'))
$ErrorActionPreference = 'Stop'
if (!(Test-Path $directory)) {
    Write-Host 'No logs yet. Start Oreach and reproduce the disconnect first.'
    exit 1
}
$desktop = [Environment]::GetFolderPath('Desktop')
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
$output = Join-Path $desktop "Chenova-Windows-logs-$stamp.zip"
$files = @(Get-ChildItem $directory -File -Filter '*.log')
if (!$files) {
    Write-Host 'No diagnostic log files found.'
    exit 1
}
Compress-Archive -LiteralPath $files.FullName -DestinationPath $output
Write-Host "Saved: $output"
Start-Process explorer.exe -ArgumentList "/select,`"$output`""
