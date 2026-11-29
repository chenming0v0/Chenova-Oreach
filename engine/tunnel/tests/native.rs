// SPDX-License-Identifier: AGPL-3.0-only
use oreach_tunnel::{Config, TunnelEngine};

#[test]
fn native_loading_and_lifecycle() {
    // CI 显式提供本次构建的库；缺失必须失败，防止空跑被当成 ABI 验收。
    let path =
        std::env::var_os("OREACH_TSNET_TEST_LIBRARY").expect("CI must provide native library");
    let engine = TunnelEngine::load(std::path::PathBuf::from(path)).unwrap();
    let state = std::env::temp_dir().join(format!("oreach-tsnet-rust-{}", std::process::id()));
    std::fs::create_dir_all(&state).unwrap();
    let config = Config {
        state_dir: state.to_string_lossy().into_owned(),
        hostname: "rust-ci".into(),
        control_url: None,
    };
    let node = engine.create(&config).unwrap();
    let cancel = engine.cancellation().unwrap();
    cancel.cancel().unwrap();
    let err = node.start(1000, Some(&cancel)).unwrap_err();
    assert_eq!(err.code, "canceled");
    assert!(!node.stop(1000).unwrap().logged_in);
    assert!(!node.stop(1000).unwrap().logged_in);
    drop(node);
    let next = engine.create(&config).unwrap();
    next.stop(1000).unwrap();
    drop(next);
    std::fs::remove_dir(state).unwrap();
}
