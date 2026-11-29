# SPDX-License-Identifier: AGPL-3.0-only
param([Parameter(Mandatory)][string]$Root, [Parameter(Mandatory)][string]$KitRoot)
. "$PSScriptRoot/cloud.ps1"
Assert-Cloud
$Root = [IO.Path]::GetFullPath($Root)
$lock = Get-Content "$PSScriptRoot/../source-manifest.json" -Raw | ConvertFrom-Json
$package = Join-Path $Root 'official-driver'
$report = [ordered]@{
    status='failed'; production_installable=$false; installation='not_tested'; signatures=@(); checks=@(); error=$null
    run_id=$env:GITHUB_RUN_ID; sha=$env:GITHUB_SHA; attempt=$env:GITHUB_RUN_ATTEMPT
    policy='umdf_iddcx_pnp_authenticode'; policy_document='virtual-display/docs/SIGNING-POLICY.md'
    kernel_policy=[ordered]@{applicable=$false; reason='Fixed UMDF DLL package; WUDFRd and IndirectKmd are Windows inbox components'; exit_code=$null}
}
try {
    foreach ($entry in $lock.package.files.PSObject.Properties) {
        $path = Join-Path $package $entry.Name
        if ((Get-FileHash $path -Algorithm SHA256).Hash.ToLowerInvariant() -ne $entry.Value) { throw "hash mismatch: $($entry.Name)" }
    }
    if (Get-ChildItem $package -Recurse -Filter '*.sys') { throw '用户模式签名规则不能用于包含第三方内核驱动的包。' }
    Invoke-Checked 'python' @("$PSScriptRoot/audit-pe.py", (Join-Path $package 'MttVDD.dll'), '--driver') (Join-Path $Root 'official-pe.json')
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
    # /kp 仅保留诊断；此固定包没有第三方内核二进制。后续 /pa 与真实安装仍是必过门槛。
    $PSNativeCommandUseErrorActionPreference = $false
    & $sign verify /v /kp (Join-Path $package 'mttvdd.cat') 2>&1 | Tee-Object -FilePath (Join-Path $Root 'kernel-signing-policy.log')
    $report.kernel_policy.exit_code = $LASTEXITCODE
    Invoke-Checked $sign @('verify','/v','/pa', (Join-Path $package 'mttvdd.cat')) (Join-Path $Root 'pnp-signing-policy.log')
    $report.checks += 'catalog PnP Authenticode policy: passed'
    foreach ($name in @('MttVDD.inf', 'MttVDD.dll')) {
        Invoke-Checked $sign @('verify','/v','/pa','/c', (Join-Path $package 'mttvdd.cat'), (Join-Path $package $name)) (Join-Path $Root "$name.catalog.log")
        $report.checks += "$name catalog membership: passed"
    }
    $report.status = 'signature_and_catalog_verified'
} catch {
    $report.error = $_.ToString()
    throw
} finally {
    $report | ConvertTo-Json -Depth 10 | Set-Content (Join-Path $Root 'windows-package-verification.json') -Encoding utf8
}
