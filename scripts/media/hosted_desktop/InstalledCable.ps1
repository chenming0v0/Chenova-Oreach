# SPDX-License-Identifier: AGPL-3.0-only
function Assert-InstalledCable($Source, [string]$Work, [string]$Evidence, $Environment) {
    Assert-HostedAudioEnvironment
    # 新装驱动的 WMI SignedDriver 视图可能尚未刷新；直接核对实际 PnP 绑定与驱动库字节。
    $devices = @($Environment.devices | Where-Object { $_.Service -eq 'VBAudioVACMME' })
    if ($devices.Count -ne 1 -or $devices[0].ConfigManagerErrorCode -ne 0 -or $devices[0].Status -ne 'OK') {
        throw 'Expected one healthy VB-CABLE device bound to VBAudioVACMME.'
    }
    $properties = @{}
    foreach ($name in @('DriverInfPath', 'DriverVersion', 'DriverProvider', 'ProblemCode')) {
        $properties[$name] = (Get-PnpDeviceProperty -InstanceId $devices[0].PNPDeviceID -KeyName "DEVPKEY_Device_$name").Data
    }
    Write-JsonFile ([ordered]@{device=$devices[0]; properties=$properties}) (Join-Path $Evidence 'installed-device.json')
    if ($properties.DriverInfPath -notmatch '^oem\d+\.inf$' -or $properties.DriverVersion -ne '3.5.2.0' -or
        $properties.DriverProvider -ne 'VB-Audio Software' -or $properties.ProblemCode -ne 0) {
        throw 'The active PnP device is not bound to the expected VB-CABLE package.'
    }
    $drivers = @(Get-WindowsDriver -Online -All | Where-Object { $_.Driver -ieq $properties.DriverInfPath })
    if ($drivers.Count -ne 1 -or $drivers[0].Version.ToString() -ne '3.5.2.0') {
        throw 'The bound driver package is missing from the Windows driver store.'
    }
    $installedRoot = Split-Path $drivers[0].OriginalFileName
    $verifiedRoot = Join-Path $Work 'vb-cable'
    $hashes = @()
    foreach ($name in @($Source.inf, $Source.catalog, $Source.driver)) {
        $installed = Join-Path $installedRoot $name
        $expected = (Get-FileHash (Join-Path $verifiedRoot $name) -Algorithm SHA256).Hash
        $actual = (Get-FileHash $installed -Algorithm SHA256).Hash
        if ($actual -ne $expected) { throw "Installed driver bytes differ from the verified package: $name" }
        $hashes += [ordered]@{path=$installed; sha256=$actual.ToLowerInvariant()}
    }
    $service = Get-CimInstance Win32_SystemDriver -Filter "Name='VBAudioVACMME'"
    if (-not $service -or $service.State -ne 'Running') { throw 'The actual VB-CABLE kernel service is not running.' }
    $loadedPath = $service.PathName.Trim('"')
    if ($loadedPath.StartsWith('\SystemRoot\', [StringComparison]::OrdinalIgnoreCase)) {
        $loadedPath = Join-Path $env:WINDIR $loadedPath.Substring(12)
    }
    if ([IO.Path]::GetFullPath($loadedPath) -ine [IO.Path]::GetFullPath((Join-Path $installedRoot $Source.driver))) {
        throw 'The running VB-CABLE service points to another driver image.'
    }
    Write-JsonFile ([ordered]@{device_id=$devices[0].PNPDeviceID; inf=$properties.DriverInfPath;
        version=$properties.DriverVersion; service_state=$service.State; loaded_path=$loadedPath;
        files=$hashes; signature='exact_bytes_of_previously_verified_catalog_and_members'}) (Join-Path $Evidence 'installed-package.json')
}
