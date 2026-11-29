// SPDX-License-Identifier: AGPL-3.0-only
fn main() {
    println!("cargo:rerun-if-env-changed=OREACH_ANDROID_HOST_LIB_DIR");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        let directory = std::env::var("OREACH_ANDROID_HOST_LIB_DIR")
            .expect("云端先构建 liboreach_android_host.so，再设置 OREACH_ANDROID_HOST_LIB_DIR");
        println!("cargo:rustc-link-search=native={directory}");
        println!("cargo:rustc-link-lib=dylib=oreach_android_host");
    }
}
