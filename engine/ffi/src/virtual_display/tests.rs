// SPDX-License-Identifier: AGPL-3.0-only
use super::{process::run_helper, Package};
use std::{collections::BTreeSet, path::PathBuf, time::Duration};

fn hosted_admin_preflight() {
    assert_eq!(std::env::var("GITHUB_ACTIONS").as_deref(), Ok("true"));
    assert_eq!(
        std::env::var("RUNNER_ENVIRONMENT").as_deref(),
        Ok("github-hosted")
    );
    assert_ne!(
        std::env::var("COMPUTERNAME")
            .unwrap_or_default()
            .to_lowercase(),
        "hei1491"
    );
    assert_eq!(
        std::env::var("OREACH_VDD_RUN_DEVICE_TEST").as_deref(),
        Ok("true")
    );
}
fn display_ids(value: &serde_json::Value) -> BTreeSet<String> {
    value
        .get("displays")
        .and_then(serde_json::Value::as_array)
        .expect("helper list must include displays")
        .iter()
        .filter_map(|display| {
            display
                .get("display_id")
                .and_then(serde_json::Value::as_str)
        })
        .map(str::to_owned)
        .collect()
}

#[test]
#[ignore = "需要真正 GitHub hosted Windows、管理员驱动包和通过 Authenticode 的随包 helper"]
fn cloud_signed_helper_adds_one_real_display_and_recovers_original_topology() {
    hosted_admin_preflight();
    let install_root =
        PathBuf::from(std::env::var("OREACH_MEDIA_INSTALL_ROOT").expect("固定 Oreach 安装根"));
    let data_root =
        PathBuf::from(std::env::var("RUNNER_TEMP").expect("GitHub 临时目录")).join("oreach-vdd95");
    let package = Package::new(&install_root, &data_root).expect("可信随包副屏资产");
    let helper = package
        .verified_helper()
        .expect("helper hash 与 Windows 签名必须有效");
    package
        .verify_driver()
        .expect("官方驱动成员 hash 和签名必须匹配");
    let before =
        run_helper(helper.clone(), &["list"], Duration::from_secs(10)).expect("真实显示器清单");
    let before_ids = display_ids(&before);
    assert!(!before_ids.is_empty(), "测试机需要既有显示器");

    let powershell = PathBuf::from(std::env::var("SystemRoot").expect("Windows system root"))
        .join("System32/WindowsPowerShell/v1.0/powershell.exe");
    let existing = std::process::Command::new(powershell)
        .args(["-NoProfile", "-NonInteractive", "-Command",
            "$p=@(Get-WindowsDriver -Online -All | Where-Object { [IO.Path]::GetFileName($_.OriginalFileName) -ieq 'MttVDD.inf' }); if($p.Count){exit 71}; exit 0"])
        .output().expect("query dedicated cloud driver store");
    assert!(
        existing.status.success(),
        "dedicated cloud runner must not contain an existing MttVDD package"
    );
    assert!(
        !before.to_string().to_lowercase().contains("mttvdd"),
        "dedicated cloud runner must not already have an MttVDD display"
    );
    package
        .install_driver(true)
        .expect("仅在此显式云端设备测试中安装签名驱动");
    let lease = package
        .start_lease(800, 600, 30, || Ok(()))
        .expect("管理员 helper lease");
    let display_id = lease
        .active_display_id()
        .expect("helper 返回真实活动 GDI display_id");
    assert!(
        !before_ids.contains(&display_id),
        "lease 必须创建本次新的 GDI 输出"
    );
    let active = run_helper(helper.clone(), &["list"], Duration::from_secs(10))
        .expect("创建后重新枚举真实显示器");
    assert!(display_ids(&active).contains(&display_id));

    lease
        .stop_and_restore()
        .expect("helper 必须移除本次设备并恢复原拓扑");
    let after = run_helper(helper.clone(), &["list"], Duration::from_secs(10))
        .expect("恢复后重新枚举显示器");
    assert_eq!(
        display_ids(&after),
        before_ids,
        "恢复后的 GDI 显示输出必须与开始时一致"
    );

    // 关闭非管理员 broker 管道代表应用进程崩溃/取消；Elevated helper 的 stdin EOF 必须恢复 CCD 拓扑。
    let interrupted = package
        .start_lease(800, 600, 30, || Ok(()))
        .expect("second helper lease");
    let interrupted_display = interrupted
        .active_display_id()
        .expect("second lease GDI id");
    assert!(!before_ids.contains(&interrupted_display));
    interrupted.interrupt();
    interrupted
        .stop_and_restore()
        .expect("EOF after broker disconnect must restore topology");
    let recovered = run_helper(helper, &["list"], Duration::from_secs(10))
        .expect("crash recovery display list");
    assert_eq!(
        display_ids(&recovered),
        before_ids,
        "broker disconnect must not leave the virtual output active"
    );
    package
        .uninstall_driver(true)
        .expect("只清理固定 hash 匹配的签名驱动包");

    if let Ok(path) = std::env::var("OREACH_VDD95_EVIDENCE") {
        let evidence = serde_json::json!({
            "status":"passed",
            "run_id":std::env::var("GITHUB_RUN_ID").unwrap_or_default(),
            "source_sha":std::env::var("GITHUB_SHA").unwrap_or_default(),
            "created_display_id":display_id,
            "display_ids_before":before_ids,
            "display_ids_after":display_ids(&after),
            "restored":true,
            "broker_eof_recovered":true,
            "driver_uninstalled":true
        });
        std::fs::write(
            path,
            serde_json::to_vec_pretty(&evidence).expect("encode evidence"),
        )
        .expect("write evidence");
    }
}
