# Oreach 原生引擎 0.2.0-control2.1

本版提供手动邀请的 Ornova QUIC v1/TLS 1.3 认证诊断通道、PKCS#8 身份恢复和 HTTPS 控制 API 客户端。实际编译、联网测试及绑定生成统一在 `engine-control2.yml` 执行。

## 接入

`oreach-ffi` 导出 `oreach_engine`，UniFFI 0.33.0 宏模式：`Engine(identityPkcs8: String?)`、`request(operation, payload)`、`shutdown()`。Kotlin 包为 `io.github.chenming0v0.oreach.ffi`。平台应在 IO 线程调用，首次创建后把 `export_identity` 返回的 `pkcs8_pem` 交给 Keystore/DPAPI SecretStore；严禁记录私钥、token 或完整邀请。

|操作|输入|成功输出|
|---|---|---|
|info|`{}`|version、protocol、transport、device_id、public_key、capabilities、status|
|listen|bind_addr，默认 `0.0.0.0:0`；可选 advertise_addr（IP）及 expected_peer_public_key|invite、expires_at（Unix 秒）、address、status=listening|
|connect|invite、可选 expected_peer_public_key|session_id、peer_device_id、peer_public_key、protocol=ornova/0.2、transport=quic-v1、status=connected|
|probe|message（最多495个UTF-8字节）|对端回传的 message、真实 rtt_ms|
|status|`{}`|status、可选 error 与 peer_device_id；连接时附 session_id/transport|
|disconnect|`{}`|status=idle|
|transport_identity|`{}`|profile、root_certificate_der、root_certificate_sha256、server_name（公开材料）|
|export_identity|`{}`|pkcs8_pem|
|backend|url、method、path、可选 body/token/certificate_pem/fingerprint|成功响应的原始 JSON；204 空正文映射为 `{}`|

稳定失败为 UniFFI `EngineError.Failure(code,detail)`，Kotlin 生成为 `EngineException.Failure`；code 包含 invalid_input、identity_changed、invitation_expired、timeout、unavailable、unsupported、io，detail 最多512个UTF-8字节。字段避免与生成的异常 `message` 属性冲突；引擎 status JSON 的 `error.message` 保持不变。非2xx HTTP响应抛异常，诊断只含状态码，不回传错误正文中的凭据。

监听端复用 Ornova DirectListener，每次只接收一个会话；新监听生成新邀请。未填写发布 IP 时用系统路由选择网卡，不发送探测数据；多网卡环境可显式传 IP。Ornova 在多次 accept 间保留待完成握手，引擎每200毫秒检查取消；连接预算8秒、probe预算3秒、HTTPS总预算10秒。disconnect/shutdown 等待后台资源回收，取消空闲监听通常在一个轮询周期内完成，取消建连直接唤醒 Quinn 后台任务；平台必须后台调用 shutdown。Android 建连与显式断开由 Application 的 controller scope 持有，Activity 重建只取消页面等待；通知停止、显式断开和服务销毁通过 epoch 拒绝迟到成功。对端不响应 probe 时进入 failed。

诊断 DATA 的应用格式为 `kind:u8 || id[16] || message:utf8`，kind=1请求、2响应；kind=3单字节为诊断关闭。随机标识及正文均需匹配。协议 DATA 上限512字节，减去17字节诊断头后，用户消息上限495个UTF-8字节；加密握手、密钥派生、传输与重放防护由 Quinn/rustls 标准实现负责。能力 `direct_udp/backend_api=true`，`stun/tailscale/media_host/media_client=false`。STUN协调、媒体、输入、驱动和进程内Tailscale尚未接入。

## HTTPS 信任

url 仅接受 `https://host[:port]` origin，path 限 `/v0` 及子路径，可带查询。拒绝URL凭据、路径跳转、重定向和非JSON body。请求body最大16KiB，响应最大1MiB。

无pin时采用WebPKI根证书及标准名称/有效期检查。fingerprint为已通过可信渠道核对的叶证书DER SHA-256（64位hex，可带冒号），每次TLS握手必须匹配，并验证名称、有效期及TLS握手签名；自签名证书也须有匹配SAN。certificate_pem可选，仅在同时提供pin时接受并核对。指纹是证书pin，设备公钥由Ornova邀请信任，二者分别保存。后端请求不复用其他origin的token或连接池。

## 云端和交接

Rust1.100.1、UniFFI0.33.0。首次由Linux job生成Cargo.lock并作为 `engine-control2-lock` 上传；Windows和Android下载相同锁文件，后续所有Cargo编译/测试使用 `--locked`。Ornova 已固定到完整提交 rev；主代理需审核云端锁后回填，云端重新生成并提交锁文件。工作流没有自动提交或推送。

绑定命令在engine目录执行：

```sh
cargo +1.100.1 run --locked --release -p oreach-bindgen -- generate <library> --language kotlin --config ffi/uniffi-desktop.toml --out-dir <output> --no-format
```

Android使用 `ffi/uniffi-android.toml`。0.33.0的 `--config` 必须使用 `[defaults.bindings.kotlin]` 等全局格式，旧平铺格式会被忽略。两个配置固定包名和库名，Android 开启 `android=true` 和 `java_8_compatible=true`，避免在 API24–27 调用 API28 才提供的 `Reference.reachabilityFence`。

上传产物：`engine-control2-linux-x64`（验收用so）、`engine-control2-windows-x64`（DLL）、`engine-control2-android-arm64`（API24 arm64 so、16KiB检查）。每份包含Kotlin绑定、Cargo.lock、BUILD.json、SHA256SUMS、依赖元数据及源码/许可。Android设备加载、JNA、APK和Windows JVM/安装器验收由平台工作流完成。
