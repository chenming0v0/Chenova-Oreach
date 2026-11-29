// SPDX-License-Identifier: AGPL-3.0-or-later

@file:OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)

import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    android {
        namespace = "dev.chenova.oreach.shared"
        compileSdk {
            version = release(37) {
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
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.jna)
        }
        getByName("commonTest").dependencies {
            implementation(kotlin("test"))
        }
        getByName("desktopTest").dependencies {
            implementation(compose.uiTest)
            implementation(compose.desktop.currentOs)
            implementation(kotlin("test"))
            implementation("junit:junit:4.13.2")
        }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("java.awt.headless", "true")
    systemProperty("skiko.renderApi", "SOFTWARE")
}
