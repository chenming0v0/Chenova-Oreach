# Oreach 进程内 tsnet

通过官方 Tailscale v1.105.0-pre.0.20261118173401-6a92f86aceb2 提供持久身份、登录、peer 状态、peer disco ping、TCP/UDP 用户态拨号及监听。Go 运行时固定 1.27.4。C ABI 版本为 1，头文件位于 `include/oreach_tsnet.h`；Rust 入口为 `engine/tunnel` 的 `TunnelEngine`。


临时跨账号线路使用 Tailcat v0.8.0。通过端侧生成的节点公钥和主账号会话交换地址，独立运行 WireGuard 和 DERP。持久 tsnet 配置与临时句柄分开。

## 构建与验收

只在 GitHub Actions 执行构建。根仓 `.github/workflows/tunnel-control.yml` 依次完成 Linux 官方 testcontrol + 本地 DERP/STUN 双节点测试、C ABI 加载、Rust 真实库调用，再构建 Windows x64 DLL 和 Android arm64-v8a SO。Windows 固定 LLVM-MinGW 20240619 UCRT，下载归档记录文件大小。Android 固定 NDK 28.2.13676358、API 28，检查每个 ELF LOAD 段满足 16KB 对齐。

必需构建选项：`CGO_ENABLED=1 GOFLAGS='-mod=readonly -tags=ts_omit_logtail'`。主包显式要求 `ts_omit_logtail`，遗漏不会产生一个带登录 URL 日志的可用动态库。依赖使用完整官方固定模块图。构建和测试统一通过 `python ci/go.py build|test ...`；此入口在构建目录复制固定 gVisor 与 Tailscale 模块并添加 `upstream/*.go.in` 中的 UDP 缓冲接口，使用临时 modfile，不修改全局模块缓存或仓库依赖锁。不能卸载 Go 动态库；Rust 的进程级缓存持有它直到进程退出。

本轮仅完成源码与静态验证，编译、链路测试结果必须以该 workflow 的实际运行记录为准。

## 应用接入

1. Windows 从安装目录加载 `oreach_tsnet.dll`；身份目录使用当前用户私有 LocalAppData，并保留用户 ACL。Android 在 `nativeLibraryDir` 提供 `liboreach_tsnet.so`，身份目录使用 `noBackupFilesDir`，并在应用私有状态目录下显式设置 `TS_LOGS_DIR`，因为官方 `logpolicy.LogsDir` 不读取 `tsnet.Server.Dir`。启动前创建日志目录、收紧为 0700 并检查可写，避免 Android 缺少缓存或临时目录时触发 Go panic。不能把状态或日志目录放入下载、共享或备份目录。Unix 目录权限由库收紧为 0700；Windows ACL 由应用私有目录继承。
2. Android 首次 start 之前调用 `TunnelEngine::network_update`，通过官方 `netmon.RegisterInterfaceGetter` 提供真实网卡数据；网络变化回调更新相同接口。需要 INTERNET/ACCESS_NETWORK_STATE，不需要 VpnService。Android 壳读取 `java.net.NetworkInterface`、`ConnectivityManager`、`LinkProperties`，字段见下述契约。缺失首次快照返回 `network_not_initialized`。
3. `create → start → login_interactive` 返回浏览器授权 URL；在用户授权后轮询 `snapshot`。`login_auth_key` 等待官方 Running 状态。返回的 `ok:true` 表示操作已完成，不必然表示已授权；必须读取 `logged_in`。
4. `peer_id` 使用 snapshot 的 stable ID。选中 TS 线路后，所有该会话的媒体连接都调用 `Node::dial`，不能使用系统 socket 连接 Tailnet IP。此函数直接调用官方 tsnet 安装的 `NetstackDialTCP/UDP`，绕开通用 Dial 的系统退路。对原生媒体库需要由引擎接入其 socket 读写回调，或在集成层实现显式本地端口转发；本库不接管系统路由。
5. `logout` 调用官方 API 并关闭所有子连接，只有官方无 node key 状态才确认完成。`stop` 终止该 Node；重复 stop 幂等。之后使用相同私有目录重新 create/start 恢复持久身份。stop 超时仍在后台有序清理，该目录返回 busy，直至清理完成。
6. 取消 token 可从别的线程调用 cancel，唤醒等待。取消登录操作只取消本次等待；若要关闭浏览器授权会话，调用 stop，或需撤销身份时调用 logout。Go/Rust 的 auth key 不提供日志或 Debug 输出；调用者仍需及时清理自己的输入控件和内存。

## JSON 契约

`oreach_tsnet_call(json,length)` 返回本库分配的 UTF-8 JSON，调用 `oreach_tsnet_free` 释放。句柄是进程内不重复分配的 uint64，不跨重启保存。未知字段拒绝。最大请求 1MiB；超时默认 10000ms，允许 1–60000ms。

成功：`{"ok":true,"result":...}`；失败：`{"ok":false,"error":{"code":"timeout","message":"操作超时"},"result":...}`。错误 result 可能包含最近探测结果或 IO 已消费字节。所有可阻塞控制请求支持 `timeout_ms` 和 `cancel_id`。

| op | 参数 | result |
|---|---|---|
| create | config:{state_dir,hostname,control_url?} | {handle} |
| start / snapshot | handle | Snapshot |
| login_interactive | handle | Snapshot，可能仍 logged_in=false 且 login_url 非空 |
| login_auth_key | handle,auth_key | Snapshot，须经官方授权 |
| logout / stop | handle | Snapshot |
| rename | handle,hostname | Snapshot；更新本机 Tailscale 节点名、同步到 Tailnet，并持久化到状态目录 |
| ping | handle,peer_id,ip? | Measurement，明确测量到 peer |
| dial | handle,network:tcp/udp,peer_id,ip?,port | {handle,local_address} |
| listen | handle,network:tcp/udp,ip?,port | {handle,local_address}；port=0 由 netstack 分配 |
| accept | handle:TCP监听句柄 | {handle,local_address} |
| udp_statistics | handle:UDP连接句柄 | {receive_buffer_bytes,receive_dropped}，当前 socket 实际接收缓冲和累计溢出包数 |
| close | handle | {}，幂等、Node 清理异步 |
| cancel_new | 无 | {handle} |
| cancel | handle:取消句柄 | {} |
| network_update | network_state | {}，仅 Android |

Snapshot 固定字段：`logged_in:boolean, display_name:string, login_url:string, backend_state:string, local_addresses:string[], peers:Peer[], self?:{id:string,name:string,tags:string[]}`。本机和 peer 都会携带 Tailscale 标签；应用仅显示带 `tag:mofo-remote` 的 peer。Tailnet 策略需允许当前登录身份申请该标签，并允许带此标签的设备互访；否则应用会提示本机尚未获标签，或连接会被 ACL 拒绝。`logged_in` 当前定义为官方 Running、有本机地址与 Self、且未过期；设备审批中和尚未授权时为 false。display_name 来自官方 UserProfile.DisplayName，空值回退 LoginName；标签设备没有用户名字时保留空值。

Peer：`id, name, tags:string[], addresses:string[], online, path, rtt_ms:number|null, measured_at:Unix毫秒|null, measurement_state, derp_region?, target_ip?`。path 为 `unknown/direct/derp/peer_relay`，仅来自成功 disco ping 的官方结果；不会把存在 home DERP 信息等同于正在走中继。measurement_state 为 `unmeasured/ok/unreachable/stale`，超过 30 秒为 stale。失败清空 RTT；探测目标不同不复用缓存。这里的 RTT 是设备路径探测，不是 HTTPS 控制服务耗时，也不证明远控媒体已启动。

NetworkState：`{default_interface,default_gateway,interfaces:[{index,mtu,name,up,loopback,multicast,point_to_point,addresses:["192.168.1.20/24","2001:db8::1/64"]}]}`。网卡数组可以为空以表示网络断开。地址保留主机位，IPv6 去除 `%zone`，前缀长度来自 InterfaceAddress；default 字段来自当前活动网络的 LinkProperties。初次必须先推送真实快照，之后 onAvailable/onLost/onLinkPropertiesChanged 更新；同一进程共享该平台快照。

## 字节 IO

`oreach_tsnet_read(handle,buffer,capacity,timeout_ms,cancel_id)` 和 `oreach_tsnet_write(handle,data,length,to,to_length,timeout_ms,cancel_id)` 返回相同 envelope，result 为 `{count,from}`。返回字符串须 free。C 缓冲只在调用期间借用；不会保存 Go 指针给 Rust。

- TCP count=0 且无错误表示 EOF；写入可部分完成，错误的 result.count / Rust Error.transferred 也必须计入，禁止重发已写前缀。
- UDP 每次调用对应一个数据报，包含零长度包；读取缓冲太小时返回 buffer_too_small，丢弃整包。发送上限 65507；接收/写入缓冲上限 65536。媒体建议使用自身协议 MTU，不把 API 上限视为合适的实际包长。
- dial 的 socket 写入 to 为空；UDP listen 的回包 to 为 read 的 from（IP:port）。PacketConn 始终在 netstack 内，权限与路由由官方 ACL/WireGuard 实现。
- `oreach_tsnet_shutdown_write(handle,timeout_ms,cancel_id)`为ABI v1追加符号，返回相同IO envelope（成功count=0/from为空），字符串仍须free。Rust接口为`Socket::shutdown_write(&self, timeout_ms: u32, cancel: Option<&Cancellation>) -> Result<(), Error>`。直接调用官方`gonet.TCPConn.CloseWrite()`发送FIN，读方向继续；不等待对端ACK。成功后重复调用幂等，后续write返回`write_closed`。UDP返回`unsupported`。
- 一个资源最多并发一读一写；shutdown_write与write串行，排队包含在同一个超时预算内。取消在提交FIN前生效；已经提交FIN则返回成功。close/stop/logout会唤醒IO、FIN排队和accept；已移除句柄返回`invalid_handle`。监听器最多保留一个未交付的accept连接。
- 原6个C ABI入口、ABI版本1与JSON字段保持兼容。Rust可加载缺少新符号的旧库，只有调用shutdown_write时返回`unsupported`；完整媒体FIN门禁必须使用本次构建的新库。
- 真实listen冲突返回稳定`address_in_use`，媒体适配器映射`PortInUse`。固定Tailscale v1.105.0-pre.0.20261118173401-6a92f86aceb2的TCP注册表和UDP Bind丢失错误类型，因此只在本次listen失败处精确匹配上游格式与实际地址参数；普通IO不映射成冲突。
- 句柄总上限 4096；Rust RAII 回收句柄，Node stop/logout 同时回收所有子句柄。显式 close 后 Rust clone 同样失效。

集成补丁、验证状态与来源依据详见根仓报告 `control/reports/42-tunnel-implementation.md`。

所有内嵌 TS UDP 拨号和监听连接在创建时将用户态接收缓冲上限设为 4 MiB，内存随积压按需使用。缓冲覆盖线程短暂停顿时的关键帧突发；TCP 保持上游配置。`udp_statistics` 不经过控制服务器，可在停帧期间读取。
