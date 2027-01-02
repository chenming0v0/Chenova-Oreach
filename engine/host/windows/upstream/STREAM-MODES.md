# 受控 Windows Sunshine 精确模式证据

固定来源仍为 `738edb646494753fed1a4e4155389ae8e6e11fba`。受控包标记与当前进程 stdout 接缝为 integration **3**。原 probe/config 事件保持版本 **1**，新增 session 观察使用版本 **2**。HostPaths 同时接受 integration2 普通启动，只有3的私有 pipe 握手完成后才支持流切换；旧 Found 日志不能生成模式表。

## 探测与 v1 发布

原 `probe_encoders` 入口持有探测锁并要求没有活动 session，先输出 begin，使上一轮表失效。编码器选择、候选回退、AVCodec fallback options 均保留上游算法。缓存命中也重新探测产品模式，最终后端来自 `encoder_for_config`。

针对所选输出、其它活动屏的尺寸及 1280×720 兼容档，按 H.264、HEVC、AV1 及 30/60/90/120/144 FPS 组成探测候选；只为实际可创建的格式生成候选。所有格式都要求 8-bit SDR、4:2:0，测试目标码率 8000kbps、单 slice、单参考帧。逐项重新创建实际显示、设备、编码 session，复用 `validate_config` 的图像转换、IDR 编码和包检查。HEVC/AV1 仅在对应上游 codec 的探测模式启用且已识别硬件 encoder 时探测；任一候选成功仍只代表该精确 `(codec,width,height,fps)` 配置通过。新测试使用独立 mailbox；不会把 dummy IDR 放入生产发送队列，也不改所选编码器的能力标志。

每项最多 8 次编码尝试，测试帧循环截止 2 秒，整轮探测检查点预算 15 秒；30 秒进程/轮次截止由 Rust 管理。驱动 API 内部阻塞由父进程原有停止/Job 终止收尾，不能靠循环截止打断驱动调用。探测与 RTSP session 分配互斥。

同一 round 内须收齐声明的全部 `(codec,尺寸,FPS)` 项，保持各项的 encoder/backend 身份与实际输出/adapter 匹配，`end.complete=true` 且至少一个 H.264 尺寸接受 30fps，才发布完整表。失败候选以 `accepted=false` 保留。H.264 仍按每尺寸从 30fps 起连续通过的最高 FPS 发布兼容包络；HEVC/AV1 则逐个成功的精确 `(codec,width,height,fps)` 组合发布，不把中间未探测或失败的 FPS 推断为可用。RTSP ANNOUNCE 按同一格式和当前表核对精确模式，拒绝不在表内的分辨率、FPS、位深、HDR、色度和分数帧率。

新轮、缺项、重复项、身份错配、未知字段、失败、超时、截断管道、停止和进程退出不会回填旧表；完整 tuple 行可重排，旧轮次忽略。每个 SunshineProcess 有独立 Observation。停止/EOF/退出将收集器永久退役；重启创建新收集器。有界许可只消费同一旧session serial的预期断开，并清除旧配置；collector等待新launch重新probe。窗口外断开仍沿原PeerClosed回收。

## stdout 白名单协议

通过上游 BOOST_LOG(info) 输出到父进程持有的 stdout，解析器消费完整行；stderr 与未见 integration v2/v3 的事件不提供能力。字段没有 PIN、令牌、证书、请求文本或指针。

`OREACH_STREAM_PROBE_V1`：

- begin：event、round、output、count=本轮实际可探测 codec 数 × 尺寸数 × 5。H.264 为兼容基线；高级 codec 仅在锁定版对应模式启用且存在可识别硬件 encoder 时进入本轮。最终 H.264 baseline encoder 尚未选定，因此 begin 不提前填写其身份。
- tuple：event、round、output、adapter、codec、encoder、backend、width、height、fps、bit_depth、hdr、accepted、stage、bitrate_bps。encoder/backend 是该格式候选的真实选择身份。
- end：event、round、output、adapter、H.264 baseline 的 encoder、backend、count、complete、baseline。end 保留原 H.264 identity；高级格式身份从各自 tuple 读取。

output 为实际 DXGI GDI 输出名，adapter 为实际 adapter LUID 的 `HighPart:LowPart`。tuple 的 accepted=true 要求 session 创建、实际尺寸/率检查、图像转换和 IDR 验证完成，stage=idr；失败阶段为 display/identity/device/configure/convert/idr/deadline/configuration。测试不能测到的身份保留空值，不能发布为支持。

`OREACH_STREAM_CONFIG_V1`：

- begin / failed：event、round、revision。
- configured：event、round、revision、codec、output、adapter、encoder、backend、width、height、fps、fps_num、fps_den、bitrate_bps、bit_depth、hdr、stage=session_created。codec、encoder 与 backend 必须匹配本轮对应格式/模式表；configured 是实际创建的 session 观察，不是能力探测结果。

实际流的异步和同步 session 创建点使用同一观察包装。AVCodec 从成功 session 的 AVCodecContext 读宽高、framerate、bit_rate；NVENC 在 SDK 和输入/输出资源全部创建后保存 initialize/config 的实际参数。revision 在当前进程单调增加，重新创建编码 session 会生成新 revision；不是冻结媒体 DTO 的 stream revision。配置观察需要匹配本轮模式表和 begin/revision，失败会清除旧值。

`bitrate_bps` 是编码器实际目标码率，包含上游 RTSP/FEC/音频/包开销调整、max_bitrate 及后端参数结果；与客户端网络预算分开。`fps_num/fps_den` 为会话目标率，两个事件都不证明持续吞吐。原配置事件保留在host diagnostics；新session事件带同一实际编码观察，并由HostStreamControl提供给公共manager的认证回执交易。冻结v1 DTO不增加字段。

## 来源与验证

补丁按锁定的受控源码与接线版本维护；Windows producer 的 BUILD-INFO 记录 integration 与补丁账本版本。

本机仅允许静态读取与内存回放，不运行构建或测试。云端先构建 integration3 Sunshine、Windows host crate/harness，再执行：

```text
cargo test --manifest-path engine/Cargo.toml -p oreach-host-windows --target x86_64-pc-windows-msvc
cargo build --manifest-path engine/Cargo.toml -p oreach-host-windows --example windows-host-harness --target x86_64-pc-windows-msvc
python -B tests/media/windows-host/run_lifecycle.py --harness <绝对exe路径> --install <绝对安装根> --output <全新绝对输出目录>
python -B tests/media/windows-host/run_exact_modes.py --harness <绝对exe路径> --install <绝对安装根> --library <绝对公共client库路径> --output <另一全新绝对输出目录>
```

`run_exact_modes` 要求 CI=true：真实30档分别验证8000/2000/14000/20000kbps，其他四档逐项验证；受v1包络拒绝时要求真实校验返回 Unsupported，不能 skip。支持档位必须真实配对、launch重新probe、创建session、核对实际目标码率并收到编码访问单元。保留既有 `run_protocol_os.py` 的30秒默认媒体/输入回归；本入口只验配置与访问单元，不声称平台呈现或120吞吐。


## 同批准流控制与观察

父进程在当前用户私有目录生成`oreach-stream-control.json`，使用随机进程实例生成pipe名。命名管道只允许当前用户、禁止远程连接、不继承；服务端以实际child PID核验由Child::spawn在创建时加入独占Job的进程，子端核验服务器PID。PIN始终走原stdin。没有此接线文件的独立直连入口保留普通启动；有文件却无法握手时直接失败。

`initialize`在首次offer发布前绑定session_id/generation/wire_media_id和revision1；`arm/drain_arm/abort/finish/query`严格携带完整交易身份、permit及旧serial。arm验证真实tuple、当前session、receipt、原route/lease与20秒期限。drain_arm由RTSP owner处理，在不持ledger锁时复用旧stop/join；session slot擦除后才产生joined。重复命令不会重新drain或延长期限，commit之后最多40秒；manager仍拥有整笔60秒和最终ACK边界。

新launch绑定真实launch.id、已认证client_cert/unique_id、实际appid及一次性permit。ANNOUNCE保留归一前configuredBitrateKbps和归一后encoder目标，匹配请求和原音频/包长后消费permit。异步及同步编码包装显式传入实际channel_data的serial，不以“下一条configured日志”认领新流。

双方公布 `live_bitrate` 时，`set_bitrate` 在当前视频帧边界调整编码目标。NVENC 优先调用 `nvEncReconfigureEncoder`。需要替换编码器的后端先准备同尺寸画面，切换时请求关键帧并延续 RTP 帧号。返回值 `encoder_kbps` 是编码目标，接收统计用于查看实际流量。

`OREACH_STREAM_SESSION_V2`固定字段为event、process_instance、sequence、session_serial、stream_revision、permit_id、observation。event取allocated/disconnected/joined/configured/failed；configured的observation为公共HostStreamReceiptV2，其他事件为null。sequence为同进程单调值，permit不是凭据；事件不含证书、PIN或指针。旧配置/旧串号不能完成新观察。预期断开后、下一probe begin前的旧V1配置丢弃，真实failed仍终止。

管道原始command/reply保存在当前用户私有`oreach-stream-events.jsonl`；stdout中白名单session原行另存`oreach-stream-stdout.log`并逐条flush。普通Stop删除这两份文件。云端在停止前复制它们与Sunshine私有日志，结合client-status.jsonl中的真实decoder/首帧及最终Applied核验同交易。模型不产生媒体成功证明。

新增真实双机入口：`tests/media/windows-host/run_stream_change.py run --role host|client`。两端使用同候选、同批准，客户端实际720p30/8000→14000→8000；公共manager/route/cached-restart及父I1/I2装配是运行前置。395须从该client认证reader保存原始v2 result_ack JSONL，作为`verify --ack-log`必需输入；不能用Applied或本机finish回复合成ACK。随后用该入口的`verify`子命令交叉核对两端结果、原始pipe/session日志、实际参数、同Surface/HWND/route、声音恢复与完整Stop，缺项直接失败。现有生命周期、精确模式、OS输入和Windows live入口保留。
