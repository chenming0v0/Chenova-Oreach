# SPDX-License-Identifier: AGPL-3.0-only
function Save-AuthenticodeEvidence([string]$File, [string]$Evidence, [string]$Label) {
    Assert-HostedAudioEnvironment
    $signature = Get-AuthenticodeSignature -LiteralPath $File
    $signature | Format-List * | Out-String -Width 240 | Set-Content (Join-Path $Evidence "$Label.authenticode.txt")
    $signature | Export-Clixml (Join-Path $Evidence "$Label.authenticode.clixml")
    if ($signature.SignerCertificate) {
        [IO.File]::WriteAllBytes((Join-Path $Evidence "$Label.signer.cer"), $signature.SignerCertificate.RawData)
    }
    if ($signature.TimeStamperCertificate) {
        [IO.File]::WriteAllBytes((Join-Path $Evidence "$Label.timestamp.cer"), $signature.TimeStamperCertificate.RawData)
    }
    return $signature
}

function Install-VerifiedCable($Source, [string]$Work, [string]$Evidence) {
    Assert-HostedAudioEnvironment
    $zip = Join-Path $Work 'VBCABLE.zip'
    Get-PinnedArchive $Source $zip (Join-Path $Evidence 'vb-cable-download.json')
    $package = Join-Path $Work 'vb-cable'
    Expand-Archive -LiteralPath $zip -DestinationPath $package
    Copy-Item (Join-Path $package 'readme.txt') (Join-Path $Evidence 'vb-cable-readme.txt')
    Copy-Item (Join-Path $package $Source.inf) (Join-Path $Evidence $Source.inf)
    Copy-Item (Join-Path $package $Source.catalog) (Join-Path $Evidence $Source.catalog)
    $installer = Join-Path $package $Source.installer
    $catalog = Join-Path $package $Source.catalog
    $installerSignature = Save-AuthenticodeEvidence $installer $Evidence 'installer'
    $catalogSignature = Save-AuthenticodeEvidence $catalog $Evidence 'catalog'
    $null = Save-AuthenticodeEvidence (Join-Path $package $Source.driver) $Evidence 'driver'
    if ($installerSignature.Status -ne 'Valid' -or
        $installerSignature.SignerCertificate.Thumbprint -ne $Source.installer_signer_thumbprint) {
        throw 'Installer Authenticode verification or pinned publisher check failed.'
    }
    if ($catalogSignature.Status -ne 'Valid' -or
        $catalogSignature.SignerCertificate.Thumbprint -ne $Source.catalog_signer_thumbprint) {
        throw 'Driver catalog Authenticode verification or pinned Microsoft publisher check failed.'
    }
    $signTools = @(Get-ChildItem "${env:ProgramFiles(x86)}/Windows Kits/10/bin/*/x64/signtool.exe" |
        Sort-Object FullName -Descending)
    if ($signTools.Count -eq 0) { throw 'Windows SDK SignTool is required; signature checking cannot be skipped.' }
    $signTool = $signTools[0].FullName
    $checks = @(
        @{ name='installer'; args=@('verify', '/pa', '/v', '/all', $installer) },
        @{ name='catalog'; args=@('verify', '/kp', '/v', $catalog) },
        @{ name='inf-membership'; args=@('verify', '/kp', '/v', '/c', $catalog, (Join-Path $package $Source.inf)) },
        @{ name='driver-membership'; args=@('verify', '/kp', '/v', '/c', $catalog, (Join-Path $package $Source.driver)) }
    )
    foreach ($check in $checks) {
        $code = Invoke-LoggedProcess $signTool $check.args (Join-Path $Evidence "signtool-$($check.name)")
        if ($code -ne 0) { throw "SignTool $($check.name) failed ($code)." }
    }
    # 安装器可能等待系统确认框；超时即失败，不点击或绕过信任提示。
    $code = Invoke-LoggedProcess $installer $Source.silent_arguments (Join-Path $Evidence 'installer') 120 $package
    if ($code -in @(3010, 1641)) {
        throw "reboot-required: installer returned $code; this hosted job cannot continue across a reboot."
    }
    if ($code -ne 0) { throw "Installer returned $code; installation has not been accepted." }
}
