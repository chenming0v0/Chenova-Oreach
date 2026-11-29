# 86 平台 Tailnet 接线与云端验证

现有 `Engine.mediaRouteTakeover(MediaRouteBinding)`、`androidMediaTakeRoute(AndroidMediaRouteBinding)` 返回的仍为平台授权任务编号。Rust 先按 session 查询同 Engine 的真实 Tailnet 批准状态，精确匹配 source/route/session/stable peer/角色/generation；非 Tailnet 会话继续 QUIC 活引用检查。两个 binding 的字段、UniFFI 导出与 media-v1 ABI 均保持兼容。

共享85生成 Tailnet `MediaAuthorization` 时，routeId/sessionId/peerDeviceId/role/generation/expiresAt 必须使用79已批准 view 的材料；profileId 和 peerPublicKey 为 `""`，source 为 `MediaAuthorizationSource.Tailscale`，tailnet 为真实 `TailnetMediaIdentity`。两个平台映射检查来源与身份字段一致。空字段不授予权限，FFI 必须领取真实 owner。TS身份和显示名称由85模型管理，平台不从 peer ID 伪造 Ornova 公钥。Surface 必须在 authorization 阶段挂载，不能等待 target。

配对材料键为 `tailnet/<base64url([current_node,local_generation,stable_peer_id])>/gamestream/v1/...`，其中 epoch 为 core 生成的随机 runtime ID。相同隔离范围用于 host 的私有状态目录。原 QUIC profile 和高级手动邀请 namespace 保留。owner 与 proxy、job 保存至停止/Closed/线程join/manager retirement/proxy shutdown 成功，busy 保留原任务编号与对象。

## 静态检查

```bash
python -B tests/media/app/check_tailnet_static.py \
  --dependency-path <现有tree-sitter目录> --baseline <baseline86.json> --output <static86.json>
```

## 仅 GitHub hosted 云端执行

基于整合86工作区后的固定提交重新构建，不以 ac7ff00 的旧运行作为86证据。主集成方负责 lock 刷新及工作流，86未修改 manifest/lock/工作流。

```bash
cargo test --locked --manifest-path engine/Cargo.toml -p oreach-ffi --lib assembly::tailnet::tests -- --test-threads=1
cargo test --locked --manifest-path engine/Cargo.toml -p oreach-ffi --test tailnet_route_boundary -- --test-threads=1
cargo test --locked --manifest-path engine/Cargo.toml -p oreach-ffi --test media_route_takeover -- --test-threads=1
cargo check --locked --manifest-path engine/Cargo.toml -p oreach-ffi --all-targets
```

普通 tailnet 单测预期4通过、2 ignored。真实云端testcontrol/DERP、tsnet库准备好后，使用79同一组真实环境变量 `OREACH_TSNET_TEST_LIBRARY/CONTROL/AUTH_KEY`、`OREACH_MEDIA_CLOUD_ACK=hosted-runner`、`RUNNER_TEMP`，单独执行：

```bash
cargo test --locked --manifest-path engine/Cargo.toml -p oreach-ffi --lib assembly::tailnet::tests::cloud -- --ignored --test-threads=1
```

预期2通过、0 ignored；覆盖真实两端明确批准、pending不领取、错误身份/角色不消费、一次领取、撤销、取消抢先领取及busy保留owner。这两项不加载Sunshine/Moonlight，不证明媒体呈现。

Windows继续74的真实DLL/绑定/stage和JUnit入口，保留原测试，新增 `TailnetMediaPlatformPortTest` 两项。Android继续75的两ABI构建、UniFFI/JNI和instrumentation，新增 `TailnetRouteMappingTest` 一项，原QUIC回归必须保留。两个平台都需真实Tailnet双方批准后做host/client四方向验收：真实首帧、停止/Closed/join、待offer/Surface/Projection时取消、登录退出/重登录、busy重试、录屏弹窗迟到返回、错误token/media/generation、同peer换登录代次不串读配对状态。API34+仍按现有仅观看边界验收。

本任务本机只运行静态检查，没有编译、单元测试runner、设备或媒体运行证据。
