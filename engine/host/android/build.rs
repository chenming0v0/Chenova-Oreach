// SPDX-License-Identifier: AGPL-3.0-only
fn main() {
    println!("cargo:rerun-if-env-changed=OREACH_ANDROID_HOST_LIB_DIR");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        match std::env::var("OREACH_ANDROID_HOST_LIB_DIR") {
            Ok(directory) => {
                println!("cargo:rustc-link-search=native={directory}");
                println!("cargo:rustc-link-lib=dylib=oreach_android_host");
            }
            Err(_) if std::env::var("OREACH_ENGINE_BINDINGS_ONLY").as_deref() == Ok("1") => {
                // 绑定生成只读取元数据，不加载媒体宿主库；完整 APK 构建仍必须提供该目录。
                println!("cargo:warning=绑定生成构建跳过 oreach_android_host 链接");
            }
            Err(error) => panic!(
                "云端先构建 liboreach_android_host.so，再设置 OREACH_ANDROID_HOST_LIB_DIR：{error}"
            ),
        }
    }
}
