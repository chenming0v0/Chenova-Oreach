// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeMultiplatform)
}

kotlin {
    android {
        namespace = "dev.chenova.oreach.shared"
        compileSdk {
            version = release(36) {
                minorApiLevel = 0
            }
        }
        minSdk = 28
    }

    jvm("desktop")

    jvmToolchain(21)

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.miuix.ui)
            implementation(libs.miuix.preference)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
