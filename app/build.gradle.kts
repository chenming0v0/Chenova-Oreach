// SPDX-License-Identifier: AGPL-3.0-only
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.tasks.compile.JavaCompile

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain(21)
    android {
        namespace = "io.github.chenming0v0.oreach.shared"
        compileSdk { version = release(37) { minorApiLevel = 0 } }
        minSdk = 24
        androidResources.enable = true
        buildToolsVersion = "37.0.0"
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    sourceSets {
        commonMain.dependencies {
            api(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.ui)
            implementation(compose.components.resources)
            implementation(libs.miuix.ui)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation("net.java.dev.jna:jna:5.19.1@aar")
            implementation(libs.kotlinx.coroutines.android)
        }
        getByName("desktopTest").dependencies {
            implementation(compose.desktop.uiTestJUnit4)
            implementation(compose.desktop.currentOs)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.jna)
            implementation(libs.kotlinx.coroutines.swing)
        }
    }
}

// 固定公共素材包名，Android、Desktop 与 Wasm 预览使用相同资源访问器。
compose.resources {
    packageOfResClass = "io.github.chenming0v0.oreach.resources"
}

// 保持 KMP 桌面 Java 编译任务与 Kotlin 的字节码目标一致。
tasks.withType<JavaCompile>().configureEach {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}
