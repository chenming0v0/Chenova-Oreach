# SPDX-License-Identifier: AGPL-3.0-only
param([Parameter(Mandatory)][string]$Root, [Parameter(Mandatory)][string]$KitRoot)
. "$PSScriptRoot/cloud.ps1"
Assert-Cloud
$Root = [IO.Path]::GetFullPath($Root)
$lock = Get-Content "$PSScriptRoot/../source-manifest.json" -Raw | ConvertFrom-Json
$package = Join-Path $Root 'official-driver'
$report = [ordered]@{ status='failed'; production_installable=$false; signatures=@(); checks=@(); error=$null }
try {
    foreach ($entry in $lock.package.files.PSObject.Properties) {
        $path = Join-Path $package $entry.Name
        if ((Get-FileHash $path -Algorithm SHA256).Hash.ToLowerInvariant() -ne $entry.Value) { throw "hash mismatch: $($entry.Name)" }
    }
    foreach ($name in @('mttvdd.cat', 'MttVDD.dll')) {
        $sig = Get-AuthenticodeSignature (Join-Path $package $name)
        $cert = $sig.SignerCertificate
        $fingerprint = if ($cert) { [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($cert.RawData)).ToLowerInvariant() } else { '' }
        $report.signatures += [ordered]@{ file=$name; status="$($sig.Status)"; message=$sig.StatusMessage; sha256=$fingerprint;
            subject=if ($cert) {$cert.Subject} else {''}; issuer=if ($cert) {$cert.Issuer} else {''};
            timestamp_subject=if ($sig.TimeStamperCertificate) {$sig.TimeStamperCertificate.Subject} else {''} }
        if ($sig.Status -ne 'Valid' -or $fingerprint -ne $lock.package.signer_certificate_sha256) { throw "signature invalid/unexpected signer: $name" }
    }
    $sign = Get-KitTool 'signtool.exe' $KitRoot
    $infverif = Get-KitTool 'infverif.exe' $KitRoot
    Invoke-Checked $infverif @('/v', (Join-Path $package 'MttVDD.inf')) (Join-Path $Root 'official-infverif.log')
    foreach ($name in @('MttVDD.inf', 'MttVDD.dll')) {
        Invoke-Checked $sign @('verify','/v','/pa','/c', (Join-Path $package 'mttvdd.cat'), (Join-Path $package $name)) (Join-Path $Root "$name.catalog.log")
        $report.checks += "$name catalog membership: passed"
    }
    # 本组件的安装门槛要求内核策略也通过；失败后不导入证书、不更改系统策略。
    Invoke-Checked $sign @('verify','/v','/kp', (Join-Path $package 'mttvdd.cat')) (Join-Path $Root 'kernel-signing-policy.log')
    $report.status = 'signature_and_catalog_verified'
} catch {
    $report.error = $_.ToString()
    throw
} finally {
    $report | ConvertTo-Json -Depth 10 | Set-Content (Join-Path $Root 'windows-package-verification.json') -Encoding utf8
}
