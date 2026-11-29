// SPDX-License-Identifier: AGPL-3.0-only
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val androidAbis = providers.gradleProperty("androidAbis").orElse("arm64-v8a").get().split(',')
require(androidAbis.size == 1 && androidAbis.single() in setOf("arm64-v8a", "x86_64")) {
    "androidAbis 必须是 arm64-v8a 或 x86_64"
}
val signingVariables = listOf(
    "CONTROL2_KEYSTORE_PATH", "CONTROL2_KEYSTORE_PASSWORD", "CONTROL2_KEY_ALIAS", "CONTROL2_KEY_PASSWORD",
)
val signingValues = signingVariables.associateWith { providers.environmentVariable(it).orNull }
val signingReady = signingValues.values.all { !it.isNullOrBlank() }

android {
    namespace = "io.github.chenming0v0.oreach.android"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    buildToolsVersion = "37.0.0"
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "io.github.chenming0v0.oreach.control2"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0-control2.1"
        ndk { abiFilters += androidAbis }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        create("control2") {
            if (signingReady) {
                storeFile = file(signingValues.getValue("CONTROL2_KEYSTORE_PATH")!!)
                storePassword = signingValues["CONTROL2_KEYSTORE_PASSWORD"]
                keyAlias = signingValues["CONTROL2_KEY_ALIAS"]
                keyPassword = signingValues["CONTROL2_KEY_PASSWORD"]
            }
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    buildTypes {
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("control2")
        }
        getByName("debug") { applicationIdSuffix = ".debug" }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("main") {
        // 这些输入由前置云端步骤生成；SourceSet 接收已解析目录，不传 Provider。
        kotlin.srcDir(layout.buildDirectory.dir("generated/uniffi/kotlin").get().asFile)
        java.srcDir("../engine/client/android/java")
        jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs").get().asFile)
    }
    packaging {
        jniLibs.useLegacyPackaging = false
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
    }
    lint { abortOnError = true }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":app"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation("org.jetbrains.compose.ui:ui:${libs.versions.compose.get()}")
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
}

val verifyNativeInputs = tasks.register("verifyNativeInputs") {
    doLast {
        androidAbis.forEach { abi ->
            check(layout.buildDirectory.file("generated/jniLibs/$abi/liboreach_engine.so").get().asFile.isFile) {
                "缺少 $abi/liboreach_engine.so；请先在 GitHub Actions 构建 Rust"
            }
        }
        check(fileTree(layout.buildDirectory.dir("generated/uniffi/kotlin")).matching {
            include("**/*.kt")
        }.files.isNotEmpty()) { "缺少 oreach-bindgen 生成的 Android Kotlin 绑定" }
    }
}
val verifyReleaseSigning = tasks.register("verifyReleaseSigning") {
    doLast {
        check(signingReady) { "release 需要完整的 CONTROL2 签名凭据" }
        check(file(signingValues.getValue("CONTROL2_KEYSTORE_PATH")!!).isFile) { "签名文件不存在" }
        check(androidAbis == listOf("arm64-v8a")) { "release 只交付 arm64-v8a" }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(verifyNativeInputs) }
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyReleaseSigning) }
