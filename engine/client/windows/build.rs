// SPDX-License-Identifier: AGPL-3.0-only
fn main() {
    // DLL 由云端独立 CMake 入口构建；Rust 不触发本机 C/C++ 编译。
    println!("cargo:rerun-if-changed=../../native/include/oreach_media_v1.h");
    println!("cargo:rerun-if-changed=native/windows_control.h");
}
