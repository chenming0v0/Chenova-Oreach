# SPDX-License-Identifier: AGPL-3.0-only
[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$EvidenceRoot)

. "$PSScriptRoot/Common.ps1"
. "$PSScriptRoot/Environment.ps1"
. "$PSScriptRoot/Cable.ps1"
. "$PSScriptRoot/InstalledCable.ps1"

$ErrorActionPreference = 'Stop'
$evidence = [IO.Path]::GetFullPath($EvidenceRoot)
$work = Join-Path $env:RUNNER_TEMP "oreach-hosted-audio-$($env:GITHUB_RUN_ID)-$($env:GITHUB_RUN_ATTEMPT)"
New-Item -ItemType Directory -Force $evidence, $work | Out-Null
$result = [ordered]@{ schema_version=1; status='failed'; stage='initializing'; identity=Get-RunIdentity; error=$null }
Write-JsonFile $result (Join-Path $evidence 'result.json')
try {
    Assert-HostedAudioEnvironment
    Copy-Item (Join-Path $PSScriptRoot 'audio-source.json') $evidence
    Copy-Item (Join-Path $PSScriptRoot 'THIRD-PARTY-NOTICES.md') $evidence
    $source = Get-Content (Join-Path $PSScriptRoot 'audio-source.json') -Raw | ConvertFrom-Json
    $started = Get-Date
    $result.stage = 'start-audio-services'
    Write-JsonFile $result (Join-Path $evidence 'result.json')
    Start-AudioServices
    $before = Save-AudioEnvironment $evidence 'before'
    $result.stage = 'verify-and-install-official-cable'
    Write-JsonFile $result (Join-Path $evidence 'result.json')
    Install-VerifiedCable $source $work $evidence
    Start-AudioServices
    $after = Save-AudioEnvironment $evidence 'after-install'
    if (($after.reboot.component_servicing -and -not $before.reboot.component_servicing) -or
        ($after.reboot.windows_update -and -not $before.reboot.windows_update) -or
        @($after.reboot.pending_file_renames | Where-Object { $_ -notin $before.reboot.pending_file_renames }).Count -gt 0 -or
        @($after.reboot.cable_problem_codes | Where-Object { $_.ConfigManagerErrorCode -eq 14 }).Count -gt 0) {
        throw 'reboot-required: signed audio driver installation needs a reboot; this hosted job cannot continue across it.'
    }
    $result.stage = 'verify-installed-driver-and-default-endpoint'
    Write-JsonFile $result (Join-Path $evidence 'result.json')
    Assert-InstalledCable $source $work $evidence $after
    Add-Type -Path (Join-Path $PSScriptRoot 'AudioEndpoints.cs')
    $endpoints = [Oreach.HostedDesktop.AudioEndpoints]::PrepareAndDescribe()
    Write-JsonFile ([ordered]@{identity=Get-RunIdentity; api='WASAPI/MMDeviceEnumerator+IPolicyConfig'; endpoints=$endpoints}) (Join-Path $evidence 'render-endpoints.json')
    $waveOut = Add-Type -MemberDefinition '[System.Runtime.InteropServices.DllImport("winmm.dll")] public static extern uint waveOutGetNumDevs();' -Name 'HostedWaveOut' -Namespace 'Oreach.HostedDesktop' -PassThru
    if ($waveOut::waveOutGetNumDevs() -lt 1) { throw 'No real Windows audio render device is exposed after setup.' }
    $result.status = 'passed'
    $result.stage = 'complete'
    $result.audio_device_count = $waveOut::waveOutGetNumDevs()
} catch {
    $result.status = 'failed'
    $result.error = $_.Exception.ToString()
    $_ | Format-List * -Force | Out-String -Width 240 | Set-Content (Join-Path $evidence 'failure.txt')
} finally {
    try { $null = Save-AudioEnvironment $evidence 'exit'; Save-DriverDiagnostics $evidence }
    catch { $result.status='failed'; $result.error="$($result.error)`nFinal environment evidence failed: $($_.Exception.Message)" }
    $result.finished_utc = [DateTime]::UtcNow.ToString('o')
    Write-JsonFile $result (Join-Path $evidence 'result.json')
    $files = @(Get-ChildItem -LiteralPath $evidence -Recurse -File | Where-Object { $_.Name -ne 'evidence-manifest.json' } | ForEach-Object {
        [ordered]@{ path=[IO.Path]::GetRelativePath($evidence, $_.FullName).Replace('\','/'); size=$_.Length; sha256=(Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() }
    })
    Write-JsonFile ([ordered]@{identity=Get-RunIdentity; files=$files}) (Join-Path $evidence 'evidence-manifest.json')
}
if ($result.status -ne 'passed') { throw "Hosted audio preparation failed at $($result.stage): $($result.error)" }
