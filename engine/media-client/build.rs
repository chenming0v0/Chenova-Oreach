// SPDX-License-Identifier: AGPL-3.0-only
fn main() {
    // 原生库由媒体 CMake 目标构建；Rust 仅按绝对安装路径动态加载。
    println!("cargo:rerun-if-changed=../native/include/oreach_media_v1.h");
    println!("cargo:rerun-if-changed=CMakeLists.txt");
}
