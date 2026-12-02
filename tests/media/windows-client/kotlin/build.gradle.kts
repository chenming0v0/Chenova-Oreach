// SPDX-License-Identifier: AGPL-3.0-only
plugins {
    kotlin("jvm") version "2.4.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
    id("org.jetbrains.compose") version "1.12.2"
}
val repositoryRoot = file("../../../..")
kotlin {
    jvmToolchain(21)
    sourceSets.main {
        // 直接编译完整窗口目录及真实共享依赖，保持公共控制器和输入屏障的语义。
        kotlin.setSrcDirs(listOf(
            repositoryRoot.resolve("desktopApp/src/main/kotlin"),
            repositoryRoot.resolve("app/src/commonMain/kotlin"),
        ))
        kotlin.include(
            "io/github/chenming0v0/oreach/desktop/media/client/**/*.kt",
            "io/github/chenming0v0/oreach/domain/**/*.kt",
            "io/github/chenming0v0/oreach/EnginePort.kt",
        )
    }
    sourceSets.test {
        kotlin.setSrcDirs(listOf(repositoryRoot.resolve("desktopApp/src/test/kotlin")))
        kotlin.include(
            "io/github/chenming0v0/oreach/desktop/media/client/DesktopInputQueueTest.kt",
            "io/github/chenming0v0/oreach/desktop/media/client/DesktopInputMapperTest.kt",
        )
    }
}
dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("net.java.dev.jna:jna:5.19.1")
    implementation("net.java.dev.jna:jna-platform:5.19.1")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
// 清单来自实际交给编译任务的源集，供云端与Git blob逐项核对。
val writeInputSourceManifest by tasks.registering {
    val output = layout.buildDirectory.dir("input-source-manifest")
    outputs.dir(output)
    doLast {
        val directory = output.get().asFile.apply { mkdirs() }
        listOf("main", "test").forEach { name ->
            val paths = kotlin.sourceSets.getByName(name).kotlin.files
                .map { it.relativeTo(repositoryRoot).invariantSeparatorsPath }.sorted()
            directory.resolve("$name.txt").writeText(paths.joinToString("\n", postfix = "\n"))
        }
    }
}
tasks.named("compileKotlin") { dependsOn(writeInputSourceManifest) }
tasks.named("compileTestKotlin") { dependsOn(writeInputSourceManifest) }
tasks.test {
    useJUnit()
    systemProperty("java.awt.headless", "false")
    testLogging { events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
