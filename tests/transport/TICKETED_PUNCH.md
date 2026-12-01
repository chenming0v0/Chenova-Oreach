# 携票客户端 loopback E2E

入口运行实际 Oreach 双 Engine，通过真实 CF HTTPS 完成注册、双方明确批准、各自签票，再核对固定 Rust 服务的验票响应与既有 Ornova QUIC/TLS 媒体授权。纯 Python 回归、Rust transport 场景通过和整体携票验收分别记录。

**当前固定来源存在门控阻断：** Onexus `e17a398c04ed538367dda65026a3f7c054254f2a` 的 `cf-edge/src/meta.ts:25` 返回 `features.punch=false`；Oreach `engine/core/src/control_plane/candidates.rs:137` 和 `transport.rs:341` 因而跳过申请票据。当前组合不能取得携票成功。入口会非零退出；`production_punch_gate_disabled` 表示观察到该阻断。若更早的真实运行失败，报告保留实际失败阶段。不得修改代理响应、手工签票、替客户端调用签票 API 或忽略该失败来得到绿灯。主任务需先决定有授权的测试能力入口，才能验收当前关闭的生产分支。

## 云端入口

workflow：`.github/workflows/engine-control2.yml`，独立 job `ticketed-punch`，`ubuntu-24.04`。仅主任务统一推送或 dispatch；本任务不触发运行。现有 Linux/Windows/Android job 不变。新增 job 严格失败，不设置 `continue-on-error`。

固定依赖：Rust `1.100.1`、Node `24.22.3`、npm `11.19.1`；Onexus 与 Oreach 各自 `--locked` 构建，CF 使用原 `package-lock.json` 的 `npm ci`；Oreach 的 Ornova 必须是 `1c2c613f3a61eea277e22368598407875ee8a011`。测试用现有 Onexus `tests/cf_punch_runtime.py` 管理真实进程、初始化 Rust 服务并核对依赖版本，CF/D1 使用同一固定 checkout 的源码与 migrations。

构建后命令（只允许真正 GitHub-hosted Linux）：

```bash
cargo +1.100.1 test --locked -p oreach-core --test ticketed_punch --no-run --message-format=json > "$RUNNER_TEMP/ticketed-build.jsonl"
# 上一条在 engine 目录运行，下一条在仓库根目录运行。
python -B tests/transport/ticketed_punch_run.py \
  --onexus-source build/onexus-ticketed \
  --build-messages "$RUNNER_TEMP/ticketed-build.jsonl" \
  --output "$RUNNER_TEMP/ticketed-client-evidence.json"
```

环境由 GitHub 提供 `GITHUB_ACTIONS=true`、`CI=true`、`RUNNER_ENVIRONMENT=github-hosted`、run/attempt/SHA/repository；必须存在真实构建的 `onexus-server` 和 `onexus-setup`、CF node_modules 及可捕获 loopback 的 tcpdump。workflow 只在临时 runner 为 tcpdump 配置抓包权限；应用和 Worker 仍以 runner 用户运行。运行入口不接受外部生产 URL 或账户。HTTPS 使用临时生成的证书并校验指纹，Worker 请求的 Host 与本次隔离 PUBLIC_ORIGIN 保持一致。

## 通过条件与证据

Rust `ticketed_punch_clients_approve_quic_cancel_revoke_and_replay` 是 ignored 集成测试，由入口用 `--exact --ignored --test-threads=1` 执行。必须实际执行且恰好一项通过。该测试复用只读的 `core/tests/support/control_media.rs::Pair`，从公开 Engine API 创建会话；使用已有测试 Platform 维持媒体租约，实际验证 mTLS 身份、session ID、media_session grant 与双向 QUIC DATAGRAM，不启动媒体捕获、编码、解码或呈现。

整体校验要求：

- 两次设备注册、四次会话创建、三次批准必须属于同一对设备；创建、批准、候选、授权、关闭和撤销的时间及 session ID 必须一致。未批准的取消会话不产生票据、候选或授权 transport，旧 route 无法领取 transport，已关闭会话不能重新批准；双方都必须明确选择/批准 `media_session`。
- 正向会话和撤销场景中，两台设备分别发出真实 `punch_grants` 请求。由固定 Onexus 原校验函数核对真实响应及 payload 的 sid/dev/peer/probe/期限/端点绑定；没有共享票据。
- HTTP 原票 hash 必须等于被动 PCAP 中实际 STUN USERNAME 的 hash；严格检查 transaction、FINGERPRINT、XOR-MAPPED-ADDRESS、UDP 来源和目的端点、时间顺序。
- STUN 来源端口必须等于该设备上传的 host 候选，后续双向 QUIC 必须继续使用这两个端口。loopback 真实映射等于 host，因此按生产逻辑不重复发布 srflx。
- TLS 认证引用的 session、grant、route、对端设备 ID/公钥与本次实际 Engine 相符，媒体租约也绑定同一 session；双向数据报载荷包含 session ID 和方向。关闭和撤销后，旧租约与双方保留的认证引用失效，双方 transport 取消，发送数据报和新建流失败，旧媒体 transport 不能再次领取。撤销 HTTP 证据必须命中这对设备中的目标设备。
- 跨会话场景只重放同设备另一真实会话签出的、仍有效的完整原始响应。必须在本会话批准后、候选发布前实际观察到双方重放，原响应 hash 完全相同，新会话不发送其中的错误票据。整个捕获期的携票请求均须归属于两次正向会话；重放场景被截留的新票、未知票以及关闭后迟发的新票都会失败。生产实现按 session/device 字段拒绝该响应并保留合法 host 直连，该直连的双向 QUIC 也必须使用本会话发布的两个 host socket。
- tcpdump 完整退出且报告零 kernel 丢包；源码 pin、锁文件、构建完成消息、实际测试计数及所有必要证据均通过。普通 host 直连成功无法满足缺失的签票/STUN 条件。

artifact `engine-ticketed-client-<run_id>-<run_attempt>` 只上传去敏 JSON：来源 SHA/文件与二进制 hash、阶段、HTTP 摘要、packet 摘要和 Rust checkpoint。真实 ticket、bearer、密码、准入秘密、原始 HTTP 响应、PCAP 和进程日志只在隔离临时目录/内存，结束时回收。进程组失败和超时也执行回收；外层有 420 秒截止与 40 秒清理预算。

报告使用 `schema_version=2`；`test_runtime_capabilities` 记录隔离 Worker 的实际响应，`production_feature_enabled` 保持 false，避免把临时测试开关误记为线上已启用。

336 的真实 Onexus 能力配置完成后，由主任务统一更新 `ticketed_punch_checks.py::ONEXUS_SHA`、本 job 的 Onexus checkout ref 和本文固定来源说明，并在 `ticketed_punch_run.py::start_cf` 生成的临时 `config["vars"]` 中接入该版本正式提供的 opt-in 字段。默认部署/线上仍关闭；代理和 Engine 不增加能力伪造或手工签票路径。

即使后续完整入口通过，结论也仅为 GitHub-hosted loopback 上的真实协议链。公网 NAT、跨网络硬件、媒体画面和生产 capability 必须另取真实证据；本入口不更改生产功能开关。

## 本机允许的回归

```bash
python -B tests/transport/test_ticketed_punch.py
```

这些测试仅运行文件、内存与 Mock，覆盖错误来源/事务/映射/socket、漏票/漏包、跨会话重放、关闭门控、零项或错误测试、失败退出、超时回收与脱敏。合成夹具不能作为真实 E2E 成功产物。
