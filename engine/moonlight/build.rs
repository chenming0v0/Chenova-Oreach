// SPDX-License-Identifier: GPL-3.0-or-later

use std::path::{Path, PathBuf};
use std::process::Command;

fn collect_link_dirs(root: &Path, dirs: &mut Vec<PathBuf>) {
    let Ok(entries) = std::fs::read_dir(root) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            collect_link_dirs(&path, dirs);
        } else if path
            .extension()
            .is_some_and(|extension| extension.eq_ignore_ascii_case("lib"))
        {
            if let Some(parent) = path.parent() {
                let parent = parent.to_path_buf();
                if !dirs.contains(&parent) {
                    dirs.push(parent);
                }
            }
        }
    }
}

fn main() {
    if !cfg!(target_os = "windows") {
        return;
    }

    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap());
    let common_dir = manifest_dir
        .join("..")
        .join("third_party")
        .join("moonlight-common-c");
    let mbedtls_dir = manifest_dir.join("third_party").join("mbedtls");

    let out_dir = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    let build_dir = out_dir.join("cmake-build");
    std::fs::create_dir_all(&build_dir).unwrap();

    let vswhere = PathBuf::from(format!(
        r"{}\Microsoft Visual Studio\Installer\vswhere.exe",
        std::env::var("ProgramFiles(x86)").unwrap_or_else(|_| r"C:\Program Files (x86)".into())
    ));
    let install_path = Command::new(&vswhere)
        .args(["-latest", "-property", "installationPath"])
        .output()
        .ok()
        .filter(|output| output.status.success())
        .and_then(|output| String::from_utf8(output.stdout).ok())
        .map(|value| value.trim().to_string())
        .filter(|value| !value.is_empty())
        .or_else(|| std::env::var("VSINSTALLDIR").ok())
        .expect("未找到 Visual Studio 安装路径（vswhere/VSINSTALLDIR）");

    let vcvars = PathBuf::from(install_path)
        .join("VC")
        .join("Auxiliary")
        .join("Build")
        .join("vcvars64.bat");
    assert!(vcvars.exists(), "vcvars64.bat 不存在: {}", vcvars.display());

    let batch = out_dir.join("build-moonlight.bat");
    let script = format!(
        "@echo off\r\n\
         call \"{}\" >nul || exit /b 1\r\n\
         cmake -S \"{}\" -B \"{}\" -G Ninja -DCMAKE_BUILD_TYPE=Release \
         -DMOONLIGHT_COMMON_DIR=\"{}\" -DMOONLIGHT_MBEDTLS_DIR=\"{}\" || exit /b 1\r\n\
         cmake --build \"{}\" --config Release || exit /b 1\r\n",
        vcvars.display(),
        manifest_dir.join("cmake").display(),
        build_dir.display(),
        common_dir.display(),
        mbedtls_dir.display(),
        build_dir.display(),
    );
    std::fs::write(&batch, script).unwrap();

    let status = Command::new("cmd")
        .arg("/C")
        .arg(&batch)
        .status()
        .expect("无法启动 cmake 构建");
    assert!(status.success(), "moonlight-common-c 构建失败");

    let mut link_dirs = Vec::new();
    collect_link_dirs(&build_dir, &mut link_dirs);
    for dir in &link_dirs {
        println!("cargo:rustc-link-search=native={}", dir.display());
    }

    println!("cargo:rustc-link-lib=static=moonlight-common-c");
    println!("cargo:rustc-link-lib=static=enet");
    println!("cargo:rustc-link-lib=static=mbedcrypto");
    if cfg!(target_os = "windows") {
        println!("cargo:rustc-link-lib=ws2_32");
        println!("cargo:rustc-link-lib=winmm");
    }

    println!("cargo:rerun-if-changed=cmake/CMakeLists.txt");
    println!("cargo:rerun-if-changed=src/ffi.rs");
    println!("cargo:rerun-if-changed=third_party/mbedtls");
}
