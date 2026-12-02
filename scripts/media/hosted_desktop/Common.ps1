# SPDX-License-Identifier: AGPL-3.0-only
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Assert-HostedAudioEnvironment {
    $branchValidation = $env:GITHUB_EVENT_NAME -eq 'workflow_dispatch' -and
        $env:GITHUB_WORKFLOW_REF -eq 'chenming0v0/Chenova-Oreach/.github/workflows/media-control2.yml@refs/heads/codex/ci-slim-safe' -and
        $env:GITHUB_REF -eq 'refs/heads/codex/ci-slim-safe'
    if ($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or
        $env:RUNNER_OS -ne 'Windows' -or ($env:GITHUB_REF -notin @('refs/heads/dev', 'refs/heads/main') -and -not $branchValidation) -or
        $env:GITHUB_REPOSITORY -ne 'chenming0v0/Chenova-Oreach' -or
        $env:COMPUTERNAME.ToLowerInvariant() -eq 'hei1491') {
        throw 'Only authorized control2 GitHub-hosted Windows execution is allowed.'
    }
    if ($env:GITHUB_SHA -notmatch '^[a-f0-9]{40}$' -or $env:GITHUB_RUN_ID -notmatch '^\d+$' -or
        $env:GITHUB_RUN_ATTEMPT -notmatch '^[1-9]\d*$' -or -not $env:RUNNER_TEMP) {
        throw 'Missing GitHub run identity.'
    }
    if (-not [Environment]::Is64BitOperatingSystem -or $env:RUNNER_ARCH -ne 'X64') {
        throw 'This acceptance requires Windows x64.'
    }
    $principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
    if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw 'The hosted runner must be elevated for signed device installation.'
    }
}

function Write-JsonFile($Value, [string]$Path) {
    $Value | ConvertTo-Json -Depth 16 | Set-Content -LiteralPath $Path -Encoding utf8
}

function Get-RunIdentity {
    [ordered]@{
        repository = $env:GITHUB_REPOSITORY; git_sha = $env:GITHUB_SHA
        run_id = $env:GITHUB_RUN_ID; run_attempt = $env:GITHUB_RUN_ATTEMPT
        ref = $env:GITHUB_REF; runner_environment = $env:RUNNER_ENVIRONMENT
        runner_os = $env:RUNNER_OS; runner_arch = $env:RUNNER_ARCH
    }
}

function Invoke-LoggedProcess {
    param([string]$File, [string[]]$Arguments, [string]$LogBase,
          [int]$TimeoutSeconds = 120, [string]$WorkingDirectory = $PWD.Path)
    Assert-HostedAudioEnvironment
    $info = [Diagnostics.ProcessStartInfo]::new()
    $info.FileName = $File
    $info.WorkingDirectory = $WorkingDirectory
    $info.UseShellExecute = $false
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    foreach ($argument in $Arguments) { $info.ArgumentList.Add($argument) }
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $info
    $started = [DateTime]::UtcNow
    $exitCode = $null
    $timedOut = $false
    try {
        if (-not $process.Start()) { throw "Cannot start $File" }
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($TimeoutSeconds * 1000)) {
            $timedOut = $true
            $process.Kill($true)
            $process.WaitForExit()
        }
        $exitCode = $process.ExitCode
        [IO.File]::WriteAllText("$LogBase.stdout.txt", $stdout.GetAwaiter().GetResult())
        [IO.File]::WriteAllText("$LogBase.stderr.txt", $stderr.GetAwaiter().GetResult())
    } finally {
        Write-JsonFile ([ordered]@{
            executable = $File; arguments = $Arguments; exit_code = $exitCode
            timed_out = $timedOut; started_utc = $started.ToString('o')
            finished_utc = [DateTime]::UtcNow.ToString('o')
        }) "$LogBase.process.json"
        $process.Dispose()
    }
    if ($timedOut) { throw "Process timed out: $File; see $LogBase (possible installer/system dialog)." }
    return $exitCode
}

function Get-PinnedArchive($Source, [string]$Destination, [string]$Evidence) {
    Assert-HostedAudioEnvironment
    Invoke-WebRequest -Uri $Source.url -OutFile $Destination -TimeoutSec 120
    $actual = (Get-FileHash -LiteralPath $Destination -Algorithm SHA256).Hash.ToLowerInvariant()
    $size = (Get-Item -LiteralPath $Destination).Length
    Write-JsonFile ([ordered]@{
        url = $Source.url; expected_sha256 = $Source.sha256; actual_sha256 = $actual
        expected_size = $Source.size; actual_size = $size
    }) $Evidence
    if ($actual -ne $Source.sha256 -or $size -ne $Source.size) {
        throw "Pinned download mismatch: $($Source.url)"
    }
}
