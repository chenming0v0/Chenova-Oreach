# SPDX-License-Identifier: AGPL-3.0-only
$ErrorActionPreference = 'Stop'
$codec = Join-Path $env:RUNNER_TEMP 'windows-qr-codec'
$main = Join-Path $codec 'src/main/kotlin'
$tests = Join-Path $codec 'src/test/kotlin'
New-Item -ItemType Directory -Path $main, $tests -Force | Out-Null
Copy-Item 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/ui/desktop/DesktopQrPixels.kt' $main
Copy-Item 'desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/WindowsLoginQr.kt' $main
Copy-Item 'desktopApp/src/test/kotlin/io/github/chenming0v0/oreach/desktop/WindowsLoginQrTest.kt' $tests
$kotlin = [regex]::Match((Get-Content 'gradle/libs.versions.toml' -Raw), '(?m)^kotlin = "([^"]+)"').Groups[1].Value
$zxing = [regex]::Match((Get-Content 'desktopApp/build.gradle.kts' -Raw), 'implementation\("(com\.google\.zxing:core:[^"]+)"\)').Groups[1].Value
if (!$kotlin -or !$zxing) { throw '找不到正式项目使用的 Kotlin 或 ZXing 版本' }
Set-Content (Join-Path $codec 'settings.gradle.kts') 'rootProject.name = "windows-qr-codec"' -Encoding utf8
@"
plugins { kotlin("jvm") version "$kotlin" }
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
dependencies {
    implementation("$zxing")
    testImplementation(kotlin("test-junit"))
}
"@ | Set-Content (Join-Path $codec 'build.gradle.kts') -Encoding utf8
& .\gradlew.bat --no-daemon --stacktrace -p $codec test
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
