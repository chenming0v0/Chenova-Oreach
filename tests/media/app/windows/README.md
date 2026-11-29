# Windows正式媒体入口验收

任务74把共享OreachApp的MediaPlatformPort正式接入Windows，控制面批准后接管同Engine、同manager的唯一RouteTransport。Canvas从authorization阶段准备，播放状态由71的真实首帧解析决定。任务66手动邀请保留在主窗口“高级 · 手动媒体邀请”，原测试继续使用该高级入口。所有编译、测试和窗口执行仅允许真正GitHub云端；本机只允许静态文件解析。

## 集成前置

1. 合并本目录ffi-dependencies.toml到engine/ffi/Cargo.toml的Windows普通依赖。根workspace当前已有media-client/media-transport/client/windows/host/windows成员，主代理统一锁文件和UniFFI绑定生成。
2. 使用65的同一MediaManager；其revoke_session(&str)与空闲授权回收逻辑必须在最终core。63当前源码已有58约定的new_quic_readers(MediaSession, Arc<SessionLease>, DatagramRequirements, MediaAcceptor, MediaDatagrams)，不要再次应用重复patch。
3. **当前真实阻塞：Ornova impl/src/transport/tls.rs:103–105固定initial_mtu/min_mtu=1200，mtu_discovery_config(None)。ENet默认MTU=1400，AudioStream接收上界=1400；facade保守要求最大DATAGRAM>=1410（包括10字节封套），因此当前代码会报mtu_unsupported，不能宣称已经有首帧。** 主代理需在Ornova/51所属范围解决控制/音频实际包上界与路径MTU的兼容：启用并验证足够的路径MTU，或让上游ENet/音频包在已知限额内生成并给装配层传回准确上界。不得虚报512/1024使构造器通过，也不得截断或自制分片。66不修改该范围。视频另外预留64字节包头/加密空间，最终packet_size取真实代理MtuPlan，初始1024。
4. 在可信安装根stage：

```text
<install>/resources/native/oreach_engine.dll
<install>/resources/native/oreach_media_client.dll
<install>/resources/native/oreach_windows_media.dll
<install>/resources/native/oreach_tsnet.dll
<install>/resources/native/<各DLL真实PE依赖>
<install>/resources/media/sunshine/sunshine.exe
<install>/resources/media/sunshine/oreach-host-build.json
<install>/resources/media/sunshine/assets/...
<install>/resources/oreach-platform.json
```

compose.application.resources.dir须指向<install>/resources；开发/测试仅用本机JVM属性oreach.install.root与oreach.native.dir显式指定。Rust通过当前函数地址查实际引擎模块，要求登记库就是当前Engine DLL，路径canonicalize后仍在安装根内。缺DLL或错误安装根明确失败；缺Sunshine由真实host capabilities/prepare报告。所有组件须保持51/52/54完整许可和对应源码。

oreach-platform.example.json的official_origin需由可信发行配置填入真实官方HTTPS origin；null不会创建官方账号档案。tailscale仅加载随包tsnet，状态放私有LocalAppData/tailscale，ACL限当前用户和SYSTEM；control_url=null使用库默认。配置成功才将官方ServerProfile注入现有OreachApp参数。没有安装系统Tailscale的代码。TS媒体仍明确不可用，不能把共享页的隧道诊断成功当作本页媒体连接。

## 云端命令

完成manifest/MTU/打包后，先在真实GitHub Windows环境生成engine和UniFFI，再执行（不在本机执行）：

```bash
cargo check --manifest-path engine/Cargo.toml -p oreach-ffi --all-targets --locked
cargo clippy --manifest-path engine/Cargo.toml -p oreach-ffi --all-targets --locked -- -D warnings
python -B tests/media/app/windows/run_cloud.py --role unit --install C:/cloud/package --private-data C:/cloud/private-unit --evidence C:/cloud/evidence-unit
```

保留既有windows-stage、verifyWindowsInputs和安装器配置；本任务不修改它们。生成绑定后Gradle使用既有Kotlin/Compose版本及新增miuix、uiTestJUnit4、kotlin-test-junit、coroutines-test 1.11.0。unit只测试控制器并发、首帧状态和整批输入，不作为真实媒体E2E。

媒体验收需要两台独立交互云端Windows（host与client各占相同六端口，不能在同一台同网络命名空间运行两端），活动桌面、真实原生包、双方可达UDP地址，以及两端都能访问的**本轮新建私有交换目录**。邀请与状态目录不得打入公开证据。两台分别执行：

```bash
# 云端被控机
python -B tests/media/app/windows/run_cloud.py --role host --install C:/cloud/package --private-data C:/cloud/private-host --evidence C:/cloud/evidence-host --exchange Z:/private/run-UNIQUE --advertise-ip HOST_REACHABLE_IP
# 云端控制机
python -B tests/media/app/windows/run_cloud.py --role client --install C:/cloud/package --private-data C:/cloud/private-client --evidence C:/cloud/evidence-client --exchange Z:/private/run-UNIQUE
```

测试通过与生产相同的MediaPanel按钮/字段发起操作：未确认时按钮禁用→核对公钥→被控监听创建/取消→两轮真实mTLS授权/host准备/client呈现≥30秒→取消/Closed→Canvas注销→shutdown_media。保存实际屏幕PNG及SHA256、实际FramePresented计数和成功回收结果。MTU/资源/首帧缺失导致失败；不生成成功占位。host不计本地首帧。当前音频为muted，OS输入反馈标not_tested，需另按54现有真实OS/OCR脚本接此正式QUIC路线验收。测试输出不包含邀请、PIN或私钥。

尚待云端核验：Rust/UniFFI/Kotlin类型与链接；真实首帧、全屏/resize/DPI/IME/键鼠整批接受和远端OS反馈；实际音频；配对PIN等待中取消、忙态窗口保留、重连；安装包重定位和官方/tsnet初始化。此目录没有执行证据，静态通过不代表这些已通过。

## 静态检查

```bash
python -B tests/media/app/windows/check_static.py --dependency-path <已有tree-sitter包目录> --output <scratch>/validation66.json
```

只解析Python AST、JSON/TOML、Rust/Kotlin语法，核对UTF-8/LF、接线与文件SHA256。DesktopInputMapper沿54记录对长类语法包歧义逐错误成员复核。Rust格式检查使用现有绝对路径rustfmt，不调用Cargo或rustup安装。

## 74共享入口集成与验证

目前工作区的ffi Windows普通依赖及desktop依赖已经具备，74没有修改lib.rs、Gradle或任何manifest。重新生成UniFFI后应出现`MediaRouteBinding`和`Engine.mediaRouteTakeover(binding): ULong`；取消/释放继续使用`mediaAuthorizationCancel/Release(id)`，启动使用`mediaStartAuthorized(id, options, surfaceId)`。新入口在Rust核对可信AuthenticatedSessionRef、引擎内部status及唯一transport lease；DTO不授予权限。Android可复用binding字段，当前此入口非Windows明确unsupported。

正式默认画面1280×720/30fps/H.264，声音静音；host使用真实枚举的首个显示器，按共享明确批准允许输入。客户端键鼠开关须可信offer包含对应能力，且71状态确认真实首帧后才能使用。音量API未装配，按钮禁用；PIN没有可信查询合同，保持null。DPAPI沿用原材料格式，正式会话以`profile/<base64url(profileId)>/gamestream/v1/<peer>/<material>`隔离，旧手动邀请命名空间保持可读。

Application所有者跨导航保留原生画面窗口；取消并发唤醒offer/挂载/start，已分配ID在Rust与Kotlin两侧留存。release先等启动任务、media.stop和Closed、授权线程及route join，随后unregister、dispose。busy保留所有者；onUiDetached交Application scope重试回收，包括auth=null的待审批disconnect。

真正GitHub托管Windows runner，在主代理整合73的route/MTU并重新生成绑定、stage完整包后执行：

```bash
cargo test --locked --manifest-path engine/Cargo.toml -p oreach-ffi --lib assembly::control_plane::tests -- --test-threads=1
cargo test --locked --manifest-path engine/Cargo.toml -p oreach-ffi --test media_route_takeover -- --test-threads=1
cargo check --locked --manifest-path engine/Cargo.toml -p oreach-ffi --all-targets
cargo clippy --locked --manifest-path engine/Cargo.toml -p oreach-ffi --all-targets -- -D warnings
python -B tests/media/app/windows/run_cloud.py --role unit --install C:/cloud/package --private-data C:/cloud/private-unit --evidence C:/cloud/evidence-unit
bash ./gradlew --no-daemon --stacktrace :app:desktopTest
```

`run_cloud.py`现在必须同时满足GITHUB_ACTIONS=true、RUNNER_ENVIRONMENT=github-hosted、Windows且机器名不是hei1491。unit保留66旧测试并新增WindowsMediaPlatformPortTest（11项）及SharedMediaMappingTest（5项）；Rust新增4项绑定/隔离单测和1项伪造DTO拒绝测试。它们验证状态、映射和所有权，不能用来认领真实呈现。

共享正式入口的真实验收使用两个独立云端Windows交互桌面及真实HTTPS控制面：

1. 登录并注册真实设备，在“我的设备/远程协助”查询媒体线路，明确发送请求；另一端核对peer/key/grant后批准。不得填写高级手动邀请。记录两端route/profile/session/role/generation的匹配结果，证据去除凭据。
2. 验证同一授权只接管一次；审批成功时仍未Streaming；host准备、client等待可信offer，真实FirstFramePresented后持续显示至少30秒并保存截图及真实帧计数。
3. 准备阶段关闭画面窗口；offer/配对/启动等待中取消；重复连接；四导航反复切换；旧target不得输入；失焦和关闭输入后远端按键释放。忙态注入由受控生命周期测试覆盖，真实资源错误时窗口应保留以便重试。
4. 停止后确认Closed、控制读者及proxy join、surface unregister，再关闭窗口；应用退出和账号撤销同样回收；同peer在不同profile下配对材料互不读取。

现有`--role host/client`仍验66高级手动链路，不代替上述共享控制面入口。云端UI自动编排须按现有71页面真实按钮操作；本轮没有执行云端编译或上述真实运行。

74本机只读静态验证命令（baseline/original来自开工快照，全部绝对路径）：

```bash
python -B tests/media/app/windows/check_shared_static.py --dependency-path <tree-sitter目录> --baseline <scratch>/baseline74.json --original <scratch>/original --output <scratch>/validation74.json
```

脚本解析完整Rust/Kotlin树及Python AST，检查行尾、可信边界、同manager/原样Accepted接线、取消锁边界、dispose顺序、共享源码保护与MTU片段逐字节一致。并行任务写入lib/platform/manifest时单独记录哈希变化，不将其当成本轮编辑。
