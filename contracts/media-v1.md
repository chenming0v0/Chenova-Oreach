# Oreach 媒体合同 v1（任务45冻结）

日期：2026-11-29。依据 control2/DECISIONS D008/D010/D011、任务37-00和报告36。
本文件与 `engine/media-api`、`engine/native/include/oreach_media_v1.h` 共同定义固定接口；本次交付为类型、traits、schema、ABI声明和验证入口。集成管理器及原生函数实现由后续任务接入。

## 1. 直接消费和版本

- Rust crate：`oreach-media-api`，库名 `oreach_media_api`。依赖只含 serde 1.0.229、zeroize 1.8.2；无平台、网络或运行时依赖。由构建owner将 `media-api` 加入 `engine/Cargo.toml` 的 members，并给消费者添加相对 path 依赖。
- Rust DTO：`src/{types,capabilities,input,pairing,events,requests}.rs`。`backend.rs` 定义 object-safe traits，异步返回 `MediaFuture<'_, T>`，可直接使用 `Arc<dyn HostBackend>`、`Arc<dyn ClientBackend>`、`Arc<dyn GameStreamRoute>`；实现中使用 `Box::pin(async move { ... })`。
- JSON：`schema/media-v1.schema.json`，Draft 2020-12。按 `#/$defs/<Rust类型名>` 校验请求或结果；schema 根用于 `{schema_version:1,type:"类型名",value:对象}` 的**离线样例包装**，包装不进入 Engine 请求或网络。
- `tools/generate_models.py` 是字段定义源，同时生成 Rust DTO 和 schema；`tools/generate_abi.py` 是 ABI 字段/符号定义源，同时生成 C 头和 Rust `native.rs`。改字段须更新生成源和对应合同，不独立手改生成物。
- `schema_version` 必须显式为整数 1；各对象拒绝未知字段。`Option<T>` 必须显式写值或 `null`，不能省略；本地观测扩展 `MediaSnapshot.display` 和 `MediaStatistics.reception` 允许省略，以兼容既有平台 sink。枚举用 snake_case；浮点必须有限；ID为非零 u64，JSON库必须保留64位整数，不能中转 IEEE double。
- ABI版本为1，与JSON版本分别校验。所有原生结构前8字节固定 `abi_version:u32, struct_size:u32`。v1要求**精确**版本和精确大小，拒绝旧/新布局；字段不扩充到同一v1结构尾部。仅64位 Windows x64、Android arm64/x86_64，自然对齐，不用 `pack`。C11/C++17和Rust均有size/align/offset静态断言。

## 2. 身份、生命周期和所有权

| 类型 | 唯一含义及失效条件 |
|---|---|
| `MediaSessionId` | 本机管理器进程内单调分配、不复用。开始配对前分配；两个进程的本机ID可以不同。 |
| `WireMediaId` | host分配的共享媒体ID，写入offer，在认证session内唯一且不复用。配对消息/UDP头的`media_id`是这个ID。 |
| `Generation` | 双方已确认的业务授权世代；`LeaseDescriptor.generation`和offer必须相等。关闭/重新授权后旧世代失效。 |
| `MediaContext` | 本机media_id、共享wire_media_id、session_id、generation的固定关联。管理器将入站wire ID映射到本机ID，禁止拿远端ID覆盖本机注册。 |
| `SessionLease` | 不可反序列化的运行时授权对象，含`LeaseDescriptor`和`Arc<dyn LeaseGuard>`。只有35认证session登记表在mTLS及业务同意后构造；描述符JSON本身无授权能力。 |
| `RouteLease` | 不可序列化的运行时租约；内部`RouteResource`持有监听器、socket、队列、取消和join状态。`RouteDescriptor`只是可序列化快照。`cancel()`快速唤醒；`GameStreamRoute::close()`等待任务全部退出。 |
| `SurfaceId/CaptureId` | 仅本进程platform registry分配，属于某个Engine token。捕获授权、Surface销毁或Engine关闭后失效；不可来自远端offer。 |
| `PlatformToken` | Engine通过本地UniFFI getter发给壳的非零查表令牌；不是指针，不传网络。不得接受远端JSON注册对象。 |
| `OperationId` | 本机单调分配；接收异步请求时即记录。停止/取消不能复用其他操作的ID。 |

`SessionLease::validate()`检查连接存活、业务授权、peer和generation；每次路由打开、本机host PIN提交、启动和输入前调用。`RouteResource::validate()`核对对应route的活跃状态和上下文。租约不能通过复制DTO“恢复”；认证session终结会撤销其全部媒体租约。

开始操作不持有Engine全局锁等待网络、系统授权或 `LiStartConnection`。Android Mutex/Windows synchronized只覆盖取实例/关闭状态。`OperationContext`提供独立`Cancellation`与事件投递器。cancel必须唤醒HTTP、配对、队列和连接等待；仅轮询一个永远不会唤醒任务的布尔值不满足合同。丢弃future不等于取消或join。

### host、client和停止

- `HostBackend::prepare(HostPrepare, OperationContext)`消费已批准的lease、完整endpoint和`HostOptions`。Android capture_id必须对应当前已授权桥。实际监听可用、显示/采集能力确认后返回`HostPrepared`并允许管理器发HostReady；进程存在不是Ready条件。
- `ClientBackend::start(ClientStart, OperationContext)`消费`Arc<RouteLease>`、offer、stream options和有效SurfaceId；执行完整配对/应用确认/launch/建流。成功返回预分配的同一media_id。01构造器注入`PairingControl`、安全存储、平台sink factory；这些依赖不成为远端请求字段。
- 单进程client最多1个活跃common-c连接，包括starting/stopping期间；第二个返回busy。v1单活动角色，切换角色先完整Closed。host只能有一个待配对attempt。能力未实现时compiled=false/available=false，不创建假成功后端。
- `interrupt`快速、可与start并发；打断HTTP和配对，在common-c连接进行中调用`LiInterruptConnection`。不得排在同一串行start调用后。stop在管理线程发取消并等待start退出，再执行`LiStopConnection`、停止sink、cleanup/join。
- 停止顺序：停止接收输入并释放已按键/按钮/触摸 → cancel/interrupt → 等待start → LiStopConnection → sink线程和回调结束 → 释放platform pin → close route → host进程/Projection停止并join → Closed。配对故障时可先取消route解除网络等待，最后仍必须join。
- stop幂等；失败必须保留可重试的回收状态，未完成回收不能发Closed或释放busy占位。后台回调只投递/合并事件，不能重入stop/destroy自身。

## 3. 能力、offer和六通道

`MediaCapabilities`分别报告host/client的compiled、available、reason、permissions、max_sessions、codecs、input、audio、displays；compiled是构建事实，available包括当前权限和设备可用性。CodecCapability填写实际实现名称、最大尺寸/fps、色深、HDR、硬件能力。InputCapabilities区分原始键盘、文本、相对/绝对鼠标、touch/tap/drag、返回/主页与无障碍需求。AudioCapabilities区分播放/系统捕获；没有音频权限不冒充已采集声音。

`MediaOffer`只由已授权业务通道发送，role固定host、protocol固定gamestream。包含base_port、实际host证书DER的SHA-256小写64位hex、显示几何、codec/input/audio能力。证书指纹绑定本次预期host；配对后仍须完成GameStream挑战/签名验证并精确固定完整DER，不能以offer指纹替代密码验证。

**首次配对的app_id时序**：applist可能要求已配对HTTPS。初始`AppSelection.app_id=null`且app_name为host配置的唯一应用名（Desktop或Android Screen）；禁止猜1。完成配对后01读取真实applist，按唯一app_name匹配，若offer已有app_id则同时匹配ID和名字；缺失/歧义返回app_not_found。发布ApplicationSelected，随后launch只接受`Application`（app_id非空非零）。snapshot.selected_app保存实际结果。后续offer可填已确认app_id。

六路固定映射，`ChannelPorts::from_base`提供构造；base B范围6..65514：

| 通道 | wire编号 | 端口 | 承载 |
|---|---:|---:|---|
| http | 0 | B | TCP；serverinfo/pair |
| https | 1 | B−5 | TCP；透明TLS/applist/launch |
| rtsp | 2 | B+21 | TCP；透明RTSP |
| video | 3 | B+9 | UDP；完整RTP/ping |
| control | 4 | B+10 | UDP；ENet/input |
| audio | 5 | B+11 | UDP；完整RTP/ping |

B+1管理Web UI不在合同内，禁止转发。LocalGameStreamEndpoint含loopback地址、B和全部六端口，不接受远端任意dial地址。v1两端同B，普通socket只接本机loopback代理；serverinfo/加密RTSP不改写。client必须实际持有完整六路bind；冲突返回port_in_use，由管理器停止未配对host、选择新B、重新prepare和发布新offer。不能只probe后释放，也不能单边改端口。端口选择由本机路由/管理器协调，不增加远端任意端口入口。

`RouteOpenRequest`显式传本机role、kind、offer、local_endpoint；host侧指向已准备服务，client侧持有代理监听。`GameStreamRoute::open`返回的endpoint才可交给01。Tailnet仍要求业务授权和固定peer；消费08用户态TCP/PacketConn，不把普通系统socket拨Tailnet IP视为已接入。

- TCP：u32大端长度（1..1024）+ UTF-8 `TcpRouteHeader` JSON，示例`{"schema_version":1,"media_id":7,"generation":2,"channel":"https"}`，之后原始字节直通。入站校验channel、lease和映射后才dial本机白名单。保留双向FIN半关闭。
- UDP：固定10字节`[1:u8, channel:u8, wire_media_id:u64大端]` + 一整个原始UDP包。合法channel仅3/4/5。generation由当前认证session及不复用的wire ID映射校验，不能在同session复用ID绕过旧包隔离。不得添加自制分片、密码、ACK或重传。
- 每路host使用独立已connect UDP socket；client学习common-c临时源端口，回包发该源端口。关闭即清除映射。每条认证QUIC只能有一个datagram reader，由35/02 dispatcher分发，不与诊断recv抢包。
- 初始packet_size=1024、16字节倍数、强制REMOTE；01启用上游ENCFLG_ALL，rikey/IV只在内部原生对象传递。根据QUIC max_datagram_size减10字节检查真实最大video/audio/ENet包；需要时缩小video packet_size。超限不能截断，无法用上游MTU设置满足时返回mtu_unsupported。视频最多64包/50ms，音频和控制独立预算，取消可打断背压。

35→02精确需求：已mTLS验证且业务同意的session登记、generation撤销通知、独占媒体控制流、open_bi/accept_bi、单消费者DATAGRAM分发、send_datagram/max_datagram_size、可唤醒取消/close。适配实际35 API，不建立第二套QUIC身份或安全握手。

## 4. 配对固定时序

`PairingMessage`包含schema_version/session_id/wire media_id/generation/attempt_id/payload。payload.kind为prepare/armed/completed/cancel，对应业务名pair.prepare/armed/completed/cancel。控制流采用u32大端长度 + UTF-8 JSON，单消息最大64KiB；每条流一个读取者。管理器按context/attempt分发邮箱，01通过PairingControl.recv读取本attempt邮箱，不能直接与管理器竞争底层recv。

1. client预分配本机media_id、operation_id，将host offer的wire ID映射到本机context，生成不复用attempt_id和四位ASCII SecretPin。
2. client发送prepare（client_unique_id、client_name、pin）。host验证当前lease、映射和唯一attempt；保存PIN，调用`arm_pairing`建立stdout/pending监听并返回。**arm不能等getservercert出现**；host随即回armed。
3. client收到匹配的armed后才执行上游getservercert。host后台调用`submit_pairing_pin`，等待无换行stdin提示（Windows）或唯一pending pairing_id（Android），对本attempt提交一次PIN。
4. submit返回只表示PIN提交已完成；Android上游pin调用若等待完整握手则必须在后台线程执行。client继续上游挑战/签名验证，精确匹配offer指纹和已固定DER，才写安全存储并发completed。host只有上游验证证据或经授权client的completed才能发布配对完成，不能由stdin写入成功推断。
5. cancel、超时、lease失效令attempt立即不可用。Windows等待stdin期间取消后须关闭route并重启受控host、复用持久state、清空旧提示/PIN，再接下一attempt。Android取消关联的上游pairing_id并关闭连接；多个pending返回pairing_ambiguous，不按不可信设备名猜选。取消入口不等待持锁的pin后台线程。

`PairingPin`是本机media_id版本（media.pair和HostBackend消费），管理器负责与当前attempt、generation和lease关联后转换到wire消息。`media.pair`只补交当前attempt的PIN，不自动建立新attempt。SecretPin Debug隐藏，Drop清零；序列化会包含PIN，调用方使用Zeroizing请求缓冲，日志不得记录完整JSON。client唯一ID一次随机生成持久化，不能每次配对改变。

安全存储key固定命名空间`gamestream/v1/<peer_device_id>/`，相对条目`client_unique_id`、`client_certificate_pem`、`client_private_key_pem`、`server_certificate_der`；设备级client唯一ID使用`gamestream/v1/local/client_unique_id`。server_certificate_der仅在上游验证成功后写入。与Ornova身份及Onexus服务器pin独立。私钥使用DPAPI/Keystore；C回调两次读由调用方分配并清零内存。host state目录是本机私有绝对路径，Android NativeHostPrepare.private_state_dir不可来自网络。

## 5. Engine::request操作、错误和事件

保留现有`request(operation:String,payload:String)->Result<String,EngineError>`。以下为最终装配必须实现的分派合同，payload最大64KiB：

| operation | 请求DTO | 成功DTO/语义 |
|---|---|---|
| media.capabilities | VersionRequest | MediaCapabilities，读取立即返回 |
| media.host.prepare | HostPrepareRequest | OperationAccepted，预分配media/operation，后台prepare |
| media.client.start | ClientStartRequest | OperationAccepted，后台完整配对/建流 |
| media.pair | PairingPin | OperationAccepted，当前attempt提交操作 |
| media.input | InputBatchRequest | InputAccepted，只代表队列接受 |
| media.snapshot | MediaTarget | MediaSnapshot，读取立即返回 |
| media.events | EventsRequest | EventsResponse，有界批次，立即返回 |
| media.cancel | CancelRequest | OperationReceipt，快速发取消；receipt.operation_id是被取消的操作 |
| media.stop | MediaTarget | OperationAccepted，单独stop操作；重复stop复用未完成stop ID |

调用接受前的无效参数、未授权、旧generation、busy、无效Surface均返回现有`EngineError::Failure`：code=MediaErrorCode的snake_case，detail为`RequestFailure`完整JSON（包含stage/detail/retryable/upstream_code），壳按schema解析；core不得截断该JSON后再放入detail。接受后的失败通过OperationCompleted(state=failed,error=...)和Error事件/snapshot发布。取消事件用cancelled，正常stop为succeeded；终结资源完成后再Closed。

为避免把接口层异常当成功，`RequestFailure`不是`Ok(String)`返回的对象。保留既有非media操作的错误格式；最终装配需在ffi转换中保留媒体结构化错误。后台错误文案须脱敏且≤512字符。

所有操作、offer、pair消息以及样例的**完整请求/响应**在`engine/media-api/schema/examples.json`；条目声明Rust类型和对应operation。schema每个字段都有定义，无省略号或动态Value DTO。

状态：Idle → AwaitingPermission / PreparingHost / Pairing → Negotiating → WaitingForFrame → Streaming → Stopping → Closed。host就绪后保持PreparingHost/Pairing，实际服务媒体时进入HostActive。失败记录error后转Stopping并回收，不让Failed状态代替资源释放。ConnectionStarted、RTP、FrameDecoded均不能触发Streaming；只有平台FramePresented产生FirstFramePresented并进入Streaming。host不得以HostActive冒充本地呈现。

事件seq为Engine范围严格递增；容量至少256，stats可合并，终结状态保存在snapshot。EventsResponse.oldest_seq是仍保留最小seq（空=0），latest_seq是已发布最大seq（初始=0），next_after_seq是本批最后seq（空=请求after_seq）。`after_seq+1 < oldest_seq`时gap=true，消费端刷新所有活跃snapshot；分页使用next_after_seq，不能用latest_seq跨过本批未读事件。after_seq大于latest_seq返回invalid_input。Closed之后拒绝该context的晚到统计/呈现；释放资源的事件队列保留最少一个轮询周期，已关闭snapshot/operation至少保留到Engine关闭。

MediaStatistics中frames_received是完整上游访问单元、decoded是解码产出、presented是实际呈现；PTS单位微秒，last_*未获得为null。audio_frames_*是每通道采样帧数，不是包或交错sample总数；played来自SDL消费/播放头/输出时间，captured来自真实系统采集。单调时钟只比较同设备时间，不能跨设备减出延迟。decoder_name/encoder_name记最终实现名。

## 6. 输入映射

每批1..32条，在排入队列前验证**整批**；接受则accepted_count等于批长，否则返回错误并且不入队任何元素。合并只能在相邻同类移动内进行，不跨越按下/抬起/文本边界。失焦和stop发ReleaseAll，后端跟踪已按键/按钮/触摸并释放；抬起不能因队列拥塞静默丢弃。

| InputEvent.kind | 上游映射与单位 |
|---|---|
| mouse_relative | dx/dy为i16，LiSendMouseMoveEvent |
| mouse_absolute | x/y为0..1；reference_width/height为1..32767的远端视频几何。转换为round(x*(w−1)),round(y*(h−1))，LiSendMousePositionEvent；移除本机letterbox。 |
| mouse_button | left/middle/right/x1/x2→1/2/3/4/5，down/up→0x07/0x08 |
| wheel | i16水平/垂直，120单位=一格，LiSendHighResHScrollEvent/HighResScrollEvent |
| key | virtual_key=0..255；down/up→0x03/0x04；modifiers位1 Shift/2 Ctrl/4 Alt/8 Meta，extended追加0x10；non_normalized→KeyboardEvent2 flags=1 |
| utf8_text | UTF-8字节长1..1024、无NUL；专用LiSendUtf8TextEvent，不重复发送IME键码；按route MTU限制进一步分块。 |
| touch | 归一化坐标/压力/椭圆轴；action down/up/move/cancel/cancel_all/hover/hover_leave→1/2/3/4/7/0/6；rotation null→0xFFFF，其余0..360。先检查host feature flag。 |
| release_all | 后端对追踪的全部按下状态发up/cancel_all；幂等。 |

Android返回/主页分别映射VK_ESCAPE(0x1B)/VK_LWIN(0x5B)的down+up，经Sunshine原输入解析到平台global action，只有对应capability=true时提供。普通Windows按实际键义处理。文本、手势失败通过MediaStage::Input的错误事件报告；accepted_count不证明远端OS已执行。原始键盘不可用的Android不宣告raw_keyboard。

## 7. 原生C ABI、回调及所有权

### 7.1 结构和缓冲

头文件完整声明对应Rust `native`模块；C符号统一`oreach_media_<动作>_v1`。01实现client_*，04实现windows_sinks_*，05实现android_sinks_*，06实现android_host_*，最终ffi/registry实现register/acquire/unregister/release_platform_pin。通过`oreach_engine`统一装配，禁止壳直接操纵common-c。Windows各模块用自己的`.def`或函数定义处dllexport仅导出自己实现的符号；共享头不统一标记全部声明dllexport，避免模块间互相要求未实现符号。

- 初始化所有顶层及嵌套结构的header，保留字段为0；输出结构也由调用方先设置header。表中所有回调必须非NULL，即便静音时audio回调仍需安全接受协议保活并不记录真实播放。
- 句柄为非零u64模块登记号，不是地址；destroy成功后失效。模块只能销毁自己分配的对象。out_handle/out_id/out_pin失败写0，不转移资源。
- `Bytes`是只读借用（data/len）；len=0允许NULL，非零必须有效。字符串是UTF-8、无尾NUL。pin/私钥缓冲用完清零。JSON不超过64KiB。
- `Buffer`由调用方分配；capacity是字节数，written返回实际/所需字节数，**不含NUL**。不足返回BUFFER_TOO_SMALL，设置所需written，不写部分结果；传NULL/capacity=0可查长度。成功written≤capacity。不得由被调用方分配后让另一运行库free。
- SecretStore.read缺key返回NOT_FOUND，remove缺key幂等OK；读写回调只接收完整命名空间key，写入持久化成功后才返回OK。
- Error由调用方提供，可传NULL；detail是嵌套Buffer。失败总是返回主错误码，同时尽力复制脱敏文案；错误文案容量不足不覆盖主错误码，detail.written仍填所需长度。code与返回码一致；upstream_code仅has_upstream_code=1时有效；stage用头文件常量。OK清零code/has_upstream_code/detail.written。
- configure/create按值复制回调表和所需JSON字段，返回后不保留输入JSON/表指针；userdata以及其目标资源存活到stop/cleanup/join结束。所有异常/panic在实现侧转成错误，不能穿C ABI。
- Endpoint.address_family为4或6，address为网络字节序IPv4前4字节/IPv6全部16字节，IPv4尾12字节为0；ports数组依次http/https/rtsp/video/control/audio；只能loopback，base和端口同§3。

### 7.2 client函数顺序（37-01）

| 函数尾名 | 输入与结果 |
|---|---|
| client_create | Events+SecretStore → handle；只创建对象，不占用全局活动流、不联网。 |
| client_configure | NativeClientConfiguration+VideoSink+AudioSink；校验context/route/codec，预留全局common-c活动名额，busy不可进入部分配置。secret_namespace必须与预期peer匹配。 |
| client_pair | NativePairRequest；只在管理器收到armed后调用，后台完整上游配对/验证/持久化。已配对时先校验固定证书；换证书返回certificate_changed，不能静默覆盖。 |
| client_list_apps | 返回ListAppsResponse JSON；首次调用获取并缓存列表，长度查询/重试读取同一快照，避免一次列表变动导致无限扩容。 |
| client_launch | NativeLaunchRequest；app来自真实列表，使用configure中的options。内部生成并保留本次rikey/IV，同一份用于launch和LiStartConnection，附LiGetLaunchUrlQueryParameters。输出sessionUrl0留在对象内。 |
| client_start | 单管理线程调用LiStartConnection；可以阻塞。成功发ConnectionStarted，返回不发FirstFramePresented。 |
| client_input | InputBatchRequest JSON → accepted_count；验证generation/ID/能力，整批预校验，再有界入队。 |
| client_interrupt | 并发安全、快速、幂等；取消HTTP/配对，连接进行中LiInterruptConnection。不会销毁对象。 |
| client_request_idr | 平台异步发现解码丢帧时投递到01管理队列，调用上游LiRequestIdrFrame；不能与停止竞争调用已失效连接。 |
| client_stop | 调用前已interrupt并等start退出；LiStopConnection、回调cleanup/join完成后释放活动名额。失败不宣告停止成功。 |
| client_destroy | 只接受从未配置或已成功stop对象；活跃返回busy；释放本模块内存，之后不得回调。 |

除interrupt和安全入队input/request_idr外，同一handle控制函数在管理线程串行。configure/start失败也必须走stop/destroy，释放部分资源和全局名额；不能靠destroy偷偷阻塞一个仍运行的start。低频调用可阻塞但必须响应interrupt和合同超时；默认配对/HTTP30秒、建流30秒，系统授权由可取消的UI等待管理。

### 7.3 video/audio sink（37-04/05）

`<platform>_sinks_capabilities`返回RoleCapabilities JSON，真实探测编解码/输出能力；不得以库能加载推断可用。

`<platform>_sinks_create(binding,context,events,...)`返回sink owner handle和两张回调表；binding来自仍持有的platform pin。wrapper将表交client_configure。表的userdata由对应平台模块分配并仅由其sinks_destroy释放。

VideoSink.capabilities的三个位分别映射上游REFERENCE_FRAME_INVALIDATION_AVC/HEVC/AV1；AudioSink.capabilities只支持ARBITRARY_AUDIO_DURATION位，其他位必须0。v1不宣告DIRECT_SUBMIT/PULL_RENDERER，使用上游解包线程提供push回调。

同一sink生命周期：setup → start → 多次submit → stop → cleanup；setup/start失败也允许stop/cleanup。setup/start/cleanup由媒体管理/上游清理线程调用，视频与音频submit可在不同线程并行；每个sink内部维护有界队列。stop与submit可并发，stop后允许安全丢弃；cleanup前01保证不再有新submit，cleanup等待解码/呈现/音频线程与回调退出。

VideoFormat.codec取头文件CODEC值，bit_depth/hdr/colorspace显式传递；colorspace取common-c COLORSPACE值（0=Rec601/1=Rec709/2=Rec2020）。VideoFrame.bytes是遍历DECODE_UNIT全部LENTRY拼成的完整access unit；H.264/HEVC为Annex-B，AV1保留上游OBU字节，不添加H.264起始码。pts_us=`presentationTimeUs`，receive/enqueue使用同一客户端单调时钟，frame_index是本流扩展的逐帧号。不得保存借用Bytes，异步解码须返回前复制。submit OK=已接受；NEED_IDR=丢弃并请求恢复，01转换DR_NEED_IDR；其他负值是实际错误并触发停止。异步队列内部丢帧/解码失败通过事件请求上游IDR，不能等永远不会到来的下一帧。

AudioFormat保留Opus sample_rate/channels/streams/coupled_streams/samples_per_frame/channel_mask/mapping[8]，支持1..8声道；mapping遵从上游输出通道顺序。AudioPacket只含压缩Opus数据、按回调顺序单调sequence及接收时间；上游audio callback没有可信PTS，不伪造与视频相同PTS。实际音频时钟由输出设备播放头构造。静音模式仍可处理协议保活，但统计audio_source=none且captured/played不增长。

`*_sinks_destroy`只在client_stop、sink cleanup全部完成后调用，活跃返回busy；之后释放platform pin。Windows只销毁SDL包装/子渲染资源，壳拥有的HWND由壳销毁。Android同步DirectByteBuffer复制完即可结束借用；Surface本体引用由registry持有。

### 7.4 Events回调

回调可以来自不同后台线程；Event/Bytes只借用到回调返回。context.media_id/wire_media_id/generation必须匹配当前会话。管理器收到后赋公共seq，不能由平台自行分配。Android用入队PTS到frame_index的本会话映射关联OnFrameRenderedListener，不把上一会话或旧Surface回调归入新context。所有事件均不可在回调内重入stop/destroy。

| kind | 必须字段 | 产生者 |
|---|---|---|
| CONNECTION_STARTED | context，其余数值0，payload空 | 01建流真实成功 |
| HOST_ACTIVE | context | 03/06真实host session活跃 |
| PAIRING_SUBMITTED / PAIRING_VERIFIED | payload=NativeAttemptRequest JSON，status=OK或负错误码 | host提交 / 01上游验证；两者不得混用 |
| FRAME_DECODED | frame_index,pts_us | 解码器实际产出 |
| FRAME_PRESENTED | frame_index,pts_us,monotonic_us | Windows RenderPresent后/非occluded成功Present；Android OnFrameRenderedListener |
| AUDIO_PLAYED | value=累计每通道播放帧数，monotonic_us | 播放设备真实进度 |
| STATISTICS | payload=MediaStatistics JSON | 对应统计来源 |
| ERROR | status负值，payload=RequestFailure JSON | 真实失败来源 |
| STOP_REQUESTED | payload为JSON字符串StopReason，如`"surface_lost"` | 系统撤销/Surface丢失等 |

未使用字段置0，payload空Bytes。一次FRAME_PRESENTED回调只对应一帧；晚到/重复frame_index由同context呈现跟踪去重。01不能发FRAME_PRESENTED。异步解码NeedIdr使用专门的IDR_REQUESTED事件（kind=11、status=OK、payload空），管理器转client_request_idr，不进入终结错误。

### 7.5 Android host（37-06）

`android_host_capabilities`返回RoleCapabilities JSON，分别报告构建、权限、采集与输入能力。

`android_host_create(events)` → `prepare(NativeHostPrepare,capture binding)` → `snapshot`返回HostPrepared JSON。prepare校验capture/显示/系统音频授权并完成实际服务可用性后返回；snapshot仅读取已准备状态，未准备返回invalid_state。private_state_dir为本机私有绝对目录，供稳定证书/配对state使用。

arm_pairing输入NativeHostArm，记录attempt+PIN并启动pending监听后返回；submit_pairing_pin输入PairingPin，实际等待匹配pending后调用nvhttp::pin。cancel_pairing输入NativeAttemptRequest，可与submit并发，唤醒/取消上游pairing_id；interrupt可与prepare/submit并发。stop终止所有session和Projection/编码/输入线程并join；destroy只接受已停止对象。06实现Sunshine平台hooks，继续上游媒体/输入/配对，不通过公共头另造媒体协议。Windows host由03直接实现Rust HostBackend、管理受控Sunshine子进程，不另要求同进程host C库。

### 7.6 平台登记（最终ffi owner）

所有register/acquire/unregister/release_platform_pin由`oreach_engine`导出并维护同一个registry。Engine增加本地getter返回PlatformToken；远端业务没有这个getter或registration输入。

- register_surface：Windows kind=WINDOWS_HWND，native_object为HWND，其余NULL；校验GetWindowThreadProcessId属于当前进程并登记壳生命周期。Android kind=ANDROID_SURFACE，jni_env和java_object是当前线程JNIEnv/局部Surface，native_object=NULL；在调用期间NewGlobalRef+ANativeWindow_fromSurface获取引用，失败回滚。JNIEnv只借用本次调用，不能跨线程保存。
- register_capture：kind=ANDROID_CAPTURE，jni_env和java_object为已授权HostCaptureBridge；创建GlobalRef，桥中持有Projection授权状态。Android权限Intent不序列化到JSON，不把一次性token重复消费。
- acquire_surface/capture：验证token归属、登记类型和未撤销状态，增加pin引用，返回out_pin和PlatformBinding。Windows native_object=HWND；Android Surface native_object=ANativeWindow、java_vm=JavaVM、java_global_ref=GlobalRef；Android capture只有JavaVM/GlobalRef。借用binding中的全部对象直到release_platform_pin，消费者不能DeleteGlobalRef/ANativeWindow_release。
- unregister：先使ID不可再acquire并投递surface_lost/capture_revoked；若存在pin返回busy，调用方驱动stop后重试。最后pin释放前仍保留原生引用；无pin时释放引用并成功注销。pending注销同ID可重试；已完成注销后再次unregister返回stale_handle。
- release_platform_pin：仅消费一次pin，无pin后允许注销完成；不隐式销毁壳拥有的HWND。壳必须在成功注销前保持HWND，Android框架已撤销可用Surface时立即停止新输出，registry引用保留到所有使用者join。
- Engine shutdown先停止全部媒体、等待pins归零，再注销所有条目，最后撤销platform_token。内部工作线程访问Java使用JavaVM attach，不能重用登记线程JNIEnv。

## 8. 验证与后续接线

Rust serde负责字段、枚举、版本、非零ID和PIN结构校验；各入口还必须调用提供的validate/validate_for方法检查跨字段语义。schema的能力输出约束由产生能力的后端负责，不能将JSON成功反序列化等同业务授权。

本机允许的只读验证（check_contract.py需要jsonschema；可用`--dependency-path`指向已有依赖目录）：

```bash
python engine/media-api/tools/generate_models.py --check
python engine/media-api/tools/generate_abi.py --check
python engine/media-api/tools/check_contract.py
```

云端：构建owner注册workspace后执行 `cargo test --manifest-path engine/Cargo.toml -p oreach-media-api`；C11、C++17分别include公共头编译，覆盖Windows UCRT64/MSVC和Android arm64/x86_64。`tests/abi_smoke.c`/`.cpp`已提供；Rust const断言在对应target的cargo check中执行。还需真实跨UCRT64/MSVC动态加载调用、缓冲不足/错误码/停止回调寿命的harness，由01/04/07实现和运行。

本阶段不接线现有core/ffi/顶层Cargo/CMake/UI。后续集成owner负责任务37-00中manager/registry/operation分发、角色装配和UI；07/后续构建任务负责workspace/native子目标/Gradle。实际四方向画面、输入、资源回收证据按报告36验收；类型和ABI检查不构成媒体运行验收。

## 本地显示与媒体接收观测

`MediaSnapshot.display` 来自当前客户端启动时已认证的 offer，提供当前共享屏幕的名称、像素尺寸、系统缩放与虚拟屏标记。它与 `reception.width/height` 的视频尺寸分别显示。

`MediaStatistics.reception` 由客户端协议桥每秒上报：`stream_instance` 标识本轮原生客户端句柄，`video_bytes` 累计收到的完整视频访问单元字节，`sample_monotonic_us` 为采样时钟，`round_trip_ms` 来自 Moonlight 控制通道 RTT。界面按同一实例的字节增量与时间增量计算 Mbps；改流、换会话及样本过期时丢弃旧基线。

`packet_loss_percent` 在视频解密后以 RTP 序号统计，包含数据与 FEC 包，等待 1024 包乱序窗口后结算缺口。重放和重复序号不增加接收数。每轮客户端独立统计，不把平台解码丢帧当成网络丢包。构建时通过 `engine/media-client/native/video_statistics.cmake` 为固定上游生成接收源码副本，保留原有上游准备树。


远控中的 Tailscale 模式来自同一设备及会话 `peer_ip` 的 disco ping 结果：`direct` 显示 P2P 直连，`derp` 显示 DERP 中继，`peer_relay` 显示节点中继。客户端首帧后开始探测，每轮完成后间隔 5 秒，单次超时 2 秒；停止时取消轮询。仅使用未过期的成功样本，失败、超过 30 秒或目标地址不匹配时显示路径待确认。统计栏和操作面板共享该状态。
