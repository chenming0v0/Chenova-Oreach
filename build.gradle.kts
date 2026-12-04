// SPDX-License-Identifier: AGPL-3.0-only
plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.kotlin.multiplatform.library) apply false
}
allprojects {
    group = "io.github.chenming0v0.oreach"
    version = "0.2.0-control2.1"
}
tasks.wrapper {
    gradleVersion = "9.7.0"
    distributionType = Wrapper.DistributionType.BIN
    distributionSha256Sum = "84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae"
}
// 在平台工作流生成绑定后执行；不隐式启动 Cargo 或修改仓库。
tasks.register("control2SharedCheck") {
    group = "verification"
    description = "执行共享状态测试与桌面共享源码编译，供云端平台工作流调用。"
    dependsOn(":app:desktopTest")
}
