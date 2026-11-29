// SPDX-License-Identifier: AGPL-3.0-only
fn main() {
    // Native 库由云端 CMake 单独构建；Cargo 不隐式启动 native 编译。
    println!("cargo:rerun-if-changed=../../native/include/oreach_media_v1.h");
    println!("cargo:rerun-if-changed=native/android_media.hpp");
}
