# SPDX-License-Identifier: AGPL-3.0-only
param([Parameter(Mandatory)][string]$Output, [ValidateSet('helper','driver')][string]$Target='helper')
. "$PSScriptRoot/cloud.ps1"
Assert-Cloud
$Output = [IO.Path]::GetFullPath($Output)
New-Item -ItemType Directory -Force $Output | Out-Null
$status = [ordered]@{target=$Target; state='failed'; signed=$false; error=$null; run_id=$env:GITHUB_RUN_ID; sha=$env:GITHUB_SHA}
try {
    if ($Target -eq 'helper') {
        Invoke-Checked 'cmake' @('-S', "$PSScriptRoot/..", '-B', "$Output/helper-build", '-A', 'x64', '-DCMAKE_SYSTEM_VERSION=10.0.26100.0') "$Output/helper-configure.log"
        Invoke-Checked 'cmake' @('--build', "$Output/helper-build", '--config', 'Release', '--parallel') "$Output/helper-build.log"
        Copy-Item "$Output/helper-build/Release/oreach-vdd*.exe" $Output
        Invoke-Checked 'python' @("$PSScriptRoot/audit-pe.py", "$Output/oreach-vdd.exe") "$Output/helper-pe.json"
    } else {
        $tools = "$Output/tools"
        Invoke-Checked 'python' @("$PSScriptRoot/toolchain.py", '--output', $tools) "$Output/toolchain.log"
        $wdk = "$tools/microsoft.windows.wdk.x64"
        $sdk = "$tools/microsoft.windows.sdk.cpp"
        $libs = "$tools/microsoft.windows.sdk.cpp.x64"
        $source = "$Output/source/Virtual-Display-Driver-b07c8cc80c95042a8b5a1a97e67c8e4a51ab8c10"
        Invoke-Checked 'cmake' @('-S', "$PSScriptRoot/driver-build", '-B', "$Output/driver-build", '-A', 'x64',
            "-DUPSTREAM=$source", "-DWDK=$wdk", "-DSDK=$sdk", "-DSDK_X64=$libs") "$Output/driver-configure.log"
        Invoke-Checked 'cmake' @('--build', "$Output/driver-build", '--config', 'Release', '--parallel') "$Output/driver-build.log"
        New-Item -ItemType Directory -Force "$Output/unsigned" | Out-Null
        Copy-Item "$Output/driver-build/Release/MttVDD.dll" "$Output/unsigned/"
        Invoke-Checked 'python' @("$PSScriptRoot/audit-pe.py", "$Output/unsigned/MttVDD.dll", '--driver', '--unsigned') "$Output/rebuilt-pe.json"
        Copy-Item "$source/Virtual Display Driver (HDR)/MttVDD/MttVDD.inf" "$Output/unsigned/"
        $stamp = Get-KitTool 'stampinf.exe' $wdk
        Invoke-Checked $stamp @('-f', "$Output/unsigned/MttVDD.inf", '-a', 'amd64', '-d', '12/24/2024', '-v', '11.30.4.434', '-u', '2.25.0') "$Output/stampinf.log"
        $inf = Get-KitTool 'infverif.exe' $wdk
        Invoke-Checked $inf @('/v', "$Output/unsigned/MttVDD.inf") "$Output/rebuilt-infverif.log"
        $inf2cat = "$wdk/c/bin/10.0.26100.0/x86/Inf2Cat.exe"
        Invoke-Checked $inf2cat @("/driver:$Output/unsigned", '/os:10_X64', '/verbose') "$Output/rebuilt-inf2cat.log"
        $cat = Get-AuthenticodeSignature "$Output/unsigned/mttvdd.cat"
        if ($cat.Status -ne 'NotSigned') { throw '重建 CAT 出现非预期签名状态。' }
        # 新 CAT 只覆盖重建文件；不复制官方 CAT、不创建自签名证书、不用于安装。
        'Unsigned source reconstruction and catalog. Not installable.' | Set-Content "$Output/unsigned/NOT-INSTALLABLE.txt"
    }
    $status.state = 'passed'
} catch {
    $status.error = $_.ToString()
    throw
} finally {
    $status | ConvertTo-Json -Depth 6 | Set-Content "$Output/$Target-build-status.json" -Encoding utf8
    if (Test-Path "$Output/$Target-build/CMakeCache.txt") { Copy-Item "$Output/$Target-build/CMakeCache.txt" "$Output/$Target-CMakeCache.txt" }
    if (Test-Path "$Output/$Target-build/CMakeFiles") {
        Get-ChildItem "$Output/$Target-build/CMakeFiles" -Recurse -Filter 'CMakeCXXCompiler.cmake' |
            Select-Object -First 1 | ForEach-Object { Copy-Item $_.FullName "$Output/$Target-compiler.cmake" }
    }
    Get-ChildItem $Output -File -Recurse | Where-Object { $_.FullName -notmatch '[\\/](tools|source|helper-build|driver-build)[\\/]' } |
        ForEach-Object { "$((Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant())  $([IO.Path]::GetRelativePath($Output, $_.FullName))" } |
        Set-Content "$Output/$Target-SHA256SUMS" -Encoding utf8
}
