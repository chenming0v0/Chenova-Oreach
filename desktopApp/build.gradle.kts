// SPDX-License-Identifier: AGPL-3.0-only

import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    sourceSets.main {
        kotlin.srcDir(layout.buildDirectory.dir("generated/uniffi/kotlin"))
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":app"))
    implementation(compose.desktop.currentOs)
    implementation(compose.foundation)
    implementation(libs.miuix.ui)
    testImplementation(kotlin("test-junit"))
    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
    implementation("com.google.zxing:core:3.5.3")
}

// 直接渲染实际托盘菜单组件，不注册系统托盘或创建可见窗口。
tasks.register<JavaExec>("renderTrayMenu") {
    group = "verification"
    description = "输出 Windows 托盘中文菜单截图及六项交互记录。"
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.chenming0v0.oreach.desktop.DesktopTrayScreenshotKt")
    args(rootProject.layout.projectDirectory.dir("dist").asFile.absolutePath)
    jvmArgs("-Dfile.encoding=UTF-8")
}

// 云端先收集实际运行依赖，再将许可清单纳入安装器和便携镜像。
val stageJvmDependencies by tasks.registering(Sync::class) {
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("generated/jvmDependencies"))
    doLast {
        val inventory = layout.buildDirectory.file("generated/appResources/common/licenses/jvm-dependencies.txt").get().asFile
        inventory.parentFile.mkdirs()
        inventory.writeText(configurations.runtimeClasspath.get().resolvedConfiguration.resolvedArtifacts
            .map { "${it.moduleVersion.id} | ${it.file.name}" }.sorted().joinToString("\n", postfix = "\n"))
    }
}

val verifyWindowsInputs by tasks.registering {
    val bindings = layout.buildDirectory.dir("generated/uniffi/kotlin")
    val resources = layout.buildDirectory.dir("generated/appResources")
    inputs.dir(bindings)
    inputs.dir(resources)
    doLast {
        check(bindings.get().asFile.walkTopDown().any { it.extension == "kt" }) {
            "缺少 UniFFI 绑定，请先执行云端 Windows 引擎构建和绑定生成步骤。"
        }
        listOf("oreach_engine.dll", "oreach_media_client.dll", "oreach_windows_media.dll", "oreach_tsnet.dll").forEach { name ->
            check(resources.get().file("windows-x64/native/$name").asFile.let { it.isFile && it.length() > 0 }) {
                "缺少正式媒体运行库 $name，请先执行 scripts/windows-stage.py。"
            }
        }
        listOf("media/sunshine/sunshine.exe", "media/sunshine/assets/web/index.html",
            "oreach-platform.json", "release-media.json", "media-compliance/clients/media-sources.zip",
            "media-compliance/sunshine/media-sources.zip", "media-compliance/tsnet/go-sources.zip",
            "media-compliance/rust/rust-sources.zip").forEach { name ->
            check(resources.get().file("common/$name").asFile.let { it.isFile && it.length() > 0 }) {
                "正式媒体发行缺少资源或对应源码：$name"
            }
        }
        check(resources.get().file("common/licenses/AGPL-3.0.txt").asFile.isFile) {
            "缺少发行许可，请先执行 scripts/windows-stage.py。"
        }
    }
}


// 对应源码不随运行镜像安装；单独随发行目录交付，避免安装包被约3.2GB源码归档撑大。
val packageAppResources by tasks.registering(Sync::class) {
    from(layout.buildDirectory.dir("generated/appResources"))
    into(layout.buildDirectory.dir("generated/appResources-package"))
    exclude("common/media-compliance/**")
}

tasks.matching {
    it.name == "createDistributable" || it.name == "packageExe" || it.name.startsWith("prepareAppResources")
}.configureEach { dependsOn(packageAppResources) }

compose.desktop {
    application {
        mainClass = "io.github.chenming0v0.oreach.desktop.MainKt"
        jvmArgs("--enable-native-access=ALL-UNNAMED", "-Dfile.encoding=UTF-8")
        buildTypes.release.proguard { isEnabled.set(false) }
        nativeDistributions {
            targetFormats(TargetFormat.Exe)
            packageName = "ChenovaOreachControl"
            packageVersion = providers.gradleProperty("oreach.packageVersion").get()
            description = "Chenova Oreach ${providers.gradleProperty("oreach.versionName").get()} Remote Desktop"
            vendor = "chenming0v0"
            includeAllModules = true
            licenseFile.set(rootProject.layout.projectDirectory.file("LICENSE"))
            appResourcesRootDir.set(layout.buildDirectory.dir("generated/appResources-package"))
            windows {
                iconFile.set(layout.projectDirectory.file("src/main/resources/oreach.ico"))
                perUserInstall = true
                dirChooser = true
                shortcut = true
                menuGroup = "Chenova Oreach Control"
                upgradeUuid = "f2bf3d95-58e5-4ec9-9359-52f3fb460cba"
            }
        }
    }
}
