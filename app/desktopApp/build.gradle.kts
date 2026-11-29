// SPDX-License-Identifier: AGPL-3.0-or-later

import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeMultiplatform)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
}

compose.desktop {
    application {
        mainClass = "dev.chenova.oreach.desktop.MainKt"
        jvmArgs += listOf("--enable-native-access=ALL-UNNAMED")

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "MoFo-Remote"
            // jpackage 的 ProductVersion 只接受三段纯数字，里程碑后缀由 CI 改名补回
            packageVersion = "0.1.0"
            description = "MoFo Remote - P2P remote control"
            vendor = "chenming0v0"

            windows {
                iconFile = project.file("src/main/resources/icon.ico")
                menu = true
                shortcut = true
                dirChooser = true
                perUserInstall = true
                // MSI 升级识别用，发布后不可更改
                upgradeUuid = "d52e3a39-d707-40da-bac7-db98c8f69ebe"
            }
        }
    }
}
