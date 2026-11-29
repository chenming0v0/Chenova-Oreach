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
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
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
        check(resources.get().file("windows-x64/native/oreach_engine.dll").asFile.isFile) {
            "缺少 Windows 引擎 DLL，请先执行 scripts/windows-stage.py。"
        }
        check(resources.get().file("common/licenses/AGPL-3.0.txt").asFile.isFile) {
            "缺少发行许可，请先执行 scripts/windows-stage.py。"
        }
    }
}

tasks.named("compileKotlin") { dependsOn(verifyWindowsInputs) }

compose.desktop {
    application {
        mainClass = "io.github.chenming0v0.oreach.desktop.MainKt"
        dependsOn("verifyWindowsInputs")
        jvmArgs("--enable-native-access=ALL-UNNAMED", "-Dfile.encoding=UTF-8")
        buildTypes.release.proguard { isEnabled.set(false) }
        nativeDistributions {
            targetFormats(TargetFormat.Exe)
            packageName = "ChenovaOreachControl2"
            packageVersion = "0.1.0"
            description = "辰夕易达 0.1.0-control2.1 · M1 连接诊断预览"
            vendor = "chenming0v0"
            includeAllModules = true
            licenseFile.set(rootProject.layout.projectDirectory.file("LICENSE"))
            appResourcesRootDir.set(layout.buildDirectory.dir("generated/appResources"))
            windows {
                perUserInstall = true
                dirChooser = true
                shortcut = true
                menuGroup = "Chenova Oreach Control2"
                upgradeUuid = "f2bf3d95-58e5-4ec9-9359-52f3fb460cba"
            }
        }
    }
}

// 首次打包就保留 WiX 的具体错误，避免插件清理后重放丢失输入。
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>().configureEach {
    verbose.set(true)
}
