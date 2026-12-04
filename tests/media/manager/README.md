# 媒体管理器58：接线与云端验证

## 装配顺序

65已合入 `integration.patch` 的core入口与core/ffi manifest，不要重复应用。Ornova使用主代理固定的f1ba4df；根workspace/lock由主代理管理。`transport-integration.patch`仍待主代理在63完成后审核并应用，给57增加消费已分配acceptor/DATAGRAM reader的构造器；65没有写media-transport。

`patch-bases.json`保留58生成时的历史SHA256。`check_static.py`现检查已合入的入口/manifest和transport patch路径边界，不在63活跃源码上重放patch。

FFI构造 `PlatformRegistry → MediaManager`，同一个manager交给core Engine并保存在FFI。所有media请求返回冻结DTO；错误保持完整RequestFailure JSON。默认没有host/client/route，capabilities准确返回未装配。

## 真实授权与单一控制流

本机平台使用 `Engine::create_media_invitation` / `connect_media_invitation`，传独立明确批准和用户确认的32字节peer key。方法复用当前Engine身份，固定Grant::MediaSession。后台listener.accept返回ApprovedMedia；也可用 `ApprovedMedia::from_authenticated(direct, expected_peer, user_confirmed, initiator, timeout)` 消费未来控制面owner交付的真实媒体DirectSession。

initiator=true是client，false是host。每个新认证session固定初始generation=1；关闭即撤销该session所有租约，重新连接必须重新批准和建立新session。管理器不接受外部构造的SessionLease、LeaseGuard或DTO作为授权。49现有diagnostic_echo引用不能进入此入口。

`authorize_media` / `MediaManager::authorize` 返回 `RouteTransport {session, incoming, datagrams, lease}`。管理器独占控制流：host在授权时先open一条流，在真实host准备和route绑定完成后写MediaOffer；client首先accept这条流，校验offer并存储，再把剩余唯一acceptor交还路由层。之后双方在相同流收发PairingMessage。每条DTO均用u32大端长度+UTF-8 JSON，最大64KiB，没有额外前缀或加密协议。

- host：authorize → incoming.take（立即可用）→ GameStreamProxy::new_quic_readers → WindowsHost/AndroidHost与MediaAdapters装配 → media.host.prepare。
- client：authorize → 等待 `media_offer()` / `received_offer()` → incoming.take → GameStreamProxy::new_quic_readers → client/sink装配 → media.client.start。
- 路由必须使用返回的lease和唯一读者；不要再调用take_acceptor/take_datagrams。host准备阶段不会等待client配对，因此没有双方等待offer的死锁。
- 客户端请求中的offer必须完整匹配控制通道收到的值，证书指纹、共享ID或能力任一替换都拒绝。media.pair只接受当前attempt的同一PIN并返回当前提交operation，重复调用不会二次写上游PIN。
- 一次媒体会话只接一个attempt；取消后完整停止并重新授权准备。旧attempt、旧wire ID和旧context不会转交下一次会话。

65已接入Onexus显式media_session申请与expected_grant批准，旧JSON默认diagnostic_echo。平台在两端media_authorized后调用 `take_media_transport(route_id)` 一次性取得读者，并通过 `media_manager()` 保留与core/FFI共享的manager。client先等received_offer，再incoming.take；host立即take后装配并prepare。连接关闭、profile退出、设备撤销或120秒到期撤销lease；TS媒体批准与控制流合同仍待制定。

## 后端与平台适配签名

`MediaAdapters`接受Arc<dyn HostBackend/ClientBackend/GameStreamRoute>；HostHooks包含 `bind_route(&MediaContext, Arc<RouteLease>)` 和 `pairing_completed(Arc<SessionLease>, PairingMessage) -> MediaFuture<'static, ()>`。52分别连接WindowsHost同名方法；闭包先clone Arc再进入async。`close_transport`必须连接57 `GameStreamProxy::shutdown`，完成会话级分发线程join；单路route.close只负责该route。

51：`MoonlightClient::new(library, manager.pairing_control(), secret_store, native_sink_factory)`。54/55用真实NativeSinkFactory注入，其VideoSink/AudioSink由51生命周期驱动；registry pin经冻结C函数获取。51已处理平台IDR通知时，不重复提供manager.request_idr回调；其他client适配器则须提供该回调。

平台注册用Engine.platform_token()，所有acquire/release/register/unregister进入同一oreach_engine。AndroidHostCaptureBridge包名按56当前实现校验。平台注册C声明、ownership和具体关闭顺序见 `engine/native/registry/README.md`。

可信初始化提供UniFFI专用 `configure_platform_official(origin)`、`configure_platform_tailscale(library_path,state_dir,hostname,control_url)`，只从本机随包配置调用。没有通用JSON动态库加载入口。手动邀请/适配器装配目前是受信Rust接口；平台入口owner在自己的生命周期桥中调用，不把后台accept/connect放进UI实例锁。

## 云端测试

所有Rust测试在入口检查GITHUB_ACTIONS=true、RUNNER_ENVIRONMENT=github-hosted。本机只执行check_static.py和rustfmt源码解析，不运行下列命令。

```bash
cargo test --manifest-path engine/Cargo.toml -p oreach-core --test media_manager_lifecycle --test media_manager_pairing -- --test-threads=1
cargo test --manifest-path engine/Cargo.toml -p oreach-ffi --test media_registry -- --test-threads=1
cargo clippy --manifest-path engine/Cargo.toml -p oreach-core -p oreach-ffi --all-targets -- -D warnings
```

- lifecycle：真实双端QUIC/mTLS及独立媒体授权；受控client/route验证启动中取消、单客户端busy、ConnectionStarted不能Streaming、首帧去重、迟到呈现拒绝、事件分页/gap、旧generation、停止失败保留pin及重试回收。
- pairing：真实认证控制流传输offer和prepare/armed/completed；host PIN future保持等待期间，独立完成消息仍可推进；拒绝completed重放，确认控制流被分离后route owner可取得唯一acceptor。
- media_registry：ABI失败输出归零、token隔离、真实Windows HWND acquire/unregister-busy/release/retry/stale；FFI完整错误JSON及默认无假后端。

真正云端交互Windows准备好52受控Sunshine包、实际显示器后：

```bash
# 环境：OREACH_MEDIA_INSTALL_ROOT=<绝对安装根>，RUNNER_TEMP由Actions提供
# 可选：OREACH_MEDIA_BASE_PORT=47989，OREACH_MEDIA_MANAGER_EVIDENCE=<报告JSON路径>
cargo test --manifest-path engine/Cargo.toml -p oreach-ffi --test media_manager_windows_host -- --ignored --test-threads=1 --nocapture
```

真实host入口消费WindowsHost+GameStreamProxy+真实媒体mTLS，执行两轮prepare→Ready→stop→Closed并检查端口重新绑定；不触发launch，因此结果明确presented_frames=0。真实client呈现、跨进程输入、音频与Android设备生命周期仍使用51/54/55/56/57的实际适配和四方向验收，由主代理完成最终平台装配后运行。

## 明确待验

本轮没有Rust类型检查、Clippy、链接、Rust测试、JNI/设备运行或GitHub dispatch结果。core入口已接线；media-transport读者patch和平台assembly仍待主代理集成。AndroidGlobalRef/Surface并发撤销、Windows DLL跨运行库回调、完整四方向媒体与输入证据尚待真正云端。端口冲突返回PortInUse并停止整会话；重试需双方重新批准、由本机host配置另一个base后重新prepare，不单边改端口。
