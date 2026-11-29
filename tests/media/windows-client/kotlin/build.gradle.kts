// SPDX-License-Identifier: AGPL-3.0-only
plugins {
    kotlin("jvm") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
    id("org.jetbrains.compose") version "1.12.2"
}
kotlin {
    jvmToolchain(21)
    sourceSets.main {
        kotlin.srcDir("../../../../desktopApp/src/main/kotlin/io/github/chenming0v0/oreach/desktop/media/client")
    }
}
dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
}
