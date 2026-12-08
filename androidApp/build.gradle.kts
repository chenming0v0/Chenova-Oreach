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
val officialOrigin = providers.gradleProperty("oreachOfficialOrigin").orElse("https://p2p.chenl.ing").get()
require(officialOrigin.isEmpty() || Regex("https://[A-Za-z0-9.-]+(?::[0-9]{1,5})?").matches(officialOrigin)) {
    "oreachOfficialOrigin 必须是可信构建配置中的 HTTPS origin"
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
        buildConfigField("String", "OFFICIAL_ORIGIN", "\"$officialOrigin\"")
        versionCode = 18
        versionName = providers.gradleProperty("oreach.versionName").get()
        val diagnosticBuild = providers.gradleProperty("oreachDiagnosticBuild").orElse("development").get()
        require(Regex("[A-Za-z0-9._-]+").matches(diagnosticBuild))
        buildConfigField("String", "DIAGNOSTIC_BUILD", "\"$diagnosticBuild\"")
        ndk { abiFilters += androidAbis }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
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
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("control2")
        }
        getByName("debug") { applicationIdSuffix = ".debug" }
    }
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("main") {
        // 这些输入由前置云端步骤生成；SourceSet 接收已解析目录，不传 Provider。
        kotlin.srcDir(layout.buildDirectory.dir("generated/uniffi/kotlin").get().asFile)
        java.srcDir("../engine/client/android/java")
        java.srcDir("../engine/client/android/compat")
        java.srcDir("../engine/client/android/vendor/moonlight-android/app/src/main/java")
        java.srcDir("../engine/host/android/java")
        jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs").get().asFile)
    }
    // 解码 Provider 与现有 debug 测试 Activity 共用变体清单，源码由解码模块维护。
    sourceSets.getByName("debug").manifest.srcFile("../engine/client/android/manifests/debug/AndroidManifest.xml")
    sourceSets.getByName("release").manifest.srcFile("../engine/client/android/manifests/release/AndroidManifest.xml")
    buildTypes.getByName("release").proguardFile("../engine/client/android/moonlight-rules.pro")
    sourceSets.getByName("androidTest") {
        assets.srcDir(layout.buildDirectory.dir("generated/androidMediaTestAssets").get().asFile)
        jniLibs.srcDir(layout.buildDirectory.dir("generated/androidMediaTestJni").get().asFile)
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
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.topjohnwu.libsu:service:6.0.0")
    implementation("io.github.iamr0s:Dhizuku-API:2.8.0")
    implementation("org.jetbrains.compose.ui:ui:${libs.versions.compose.get()}")
    implementation("org.jcodec:jcodec:0.2.5")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

val verifyNativeInputs = tasks.register("verifyNativeInputs") {
    doLast {
        androidAbis.forEach { abi ->
            listOf("oreach_engine", "oreach_android_host", "oreach_android_media", "oreach_media_client", "oreach_tsnet").forEach { name ->
                check(layout.buildDirectory.file("generated/jniLibs/$abi/lib$name.so").get().asFile.isFile) {
                    "缺少 $abi/lib$name.so；请先在 GitHub Actions 构建对应原生组件"
                }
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

val verifyMediaTestInputs = tasks.register("verifyMediaTestInputs") {
    doLast {
        if (providers.gradleProperty("mediaInstrumentation").orNull == "true") {
            listOf("android-media/video.au", "android-media/audio.opus", "media/tone.wav").forEach { name ->
                check(layout.buildDirectory.file("generated/androidMediaTestAssets/$name").get().asFile.isFile) {
                    "缺少真实云端媒体夹具 $name"
                }
            }
            check(layout.buildDirectory.file("generated/androidMediaTestJni/${androidAbis.single()}/liboreach_android_media_test.so")
                .get().asFile.isFile) { "缺少生产 sink instrumentation JNI" }
        }
    }
}
tasks.matching { it.name == "preDebugAndroidTestBuild" }.configureEach { dependsOn(verifyMediaTestInputs) }
