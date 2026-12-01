# 受控 Windows Sunshine 精确模式证据

固定来源仍为 `738edb646494753fed1a4e4155389ae8e6e11fba`，归档 SHA256 为 `c87d9ef6bf52c0948b510beed3db379d2dad7f3fcea1a4218b4b40079dfd66bb`。受控包标记与当前进程 stdout 接缝升级为 integration **2**；结构化事件各自使用版本 **1**。旧包在 HostPaths 校验阶段拒绝，旧 Found 日志不能生成精确模式表。

## 探测与 v1 发布

原 `probe_encoders` 入口持有探测锁并要求没有活动 session，先输出 begin，使上一轮表失效。编码器选择、候选回退、AVCodec fallback options 均保留上游算法。缓存命中也重新探测产品模式，最终后端来自 `encoder_for_config`。

候选固定为 H.264、1280×720、8-bit SDR、4:2:0，FPS 为 30/60/90/120/144；测试目标码率 8000kbps、单 slice、单参考帧。逐项重新创建实际显示、设备、编码 session，复用 `validate_config` 的图像转换、IDR 编码和包检查。新测试使用独立 mailbox；不会把 dummy IDR 放入生产发送队列，也不改所选编码器的能力标志。

每项最多 8 次编码尝试，测试帧循环截止 2 秒，五档循环截止 15 秒；30 秒进程/轮次截止由 Rust 管理。驱动 API 内部阻塞由父进程原有停止/Job 终止收尾，不能靠循环截止打断驱动调用。探测与 RTSP session 分配互斥。

只有 5 项结果齐全、同 round/output/adapter/encoder/backend、end.complete=true 且真实 30 档接受，才发布一张完整表。高档失败以 accepted=false 保留。v1 `CodecCapability` 只有 max_width/max_height/max_fps，不能表示有洞模式：发布 1280×720 以及从30起连续接受的产品档位上限；例如30/60通过、90失败、120/144通过时只发布60。精确矩阵留在私有 diagnostics。RTSP ANNOUNCE 再按当前表核对精确模式，拒绝不在表内的分辨率、FPS、位深、HDR、色度和分数帧率。

新轮、缺项、重复项、身份错配、未知字段、失败、超时、截断管道、停止和进程退出不会回填旧表；完整 tuple 行可重排，旧轮次忽略。每个 SunshineProcess 有独立 Observation。停止/EOF/退出将收集器永久退役；重启创建新收集器。断线仍沿原 PeerClosed 语义回收。

## stdout 白名单协议

通过上游 BOOST_LOG(info) 输出到父进程持有的 stdout，解析器消费完整行；stderr 与未见 integration v2 的事件不提供能力。字段没有 PIN、令牌、证书、请求文本或指针。

`OREACH_STREAM_PROBE_V1`：

- begin：event、round、output、count=5。最终编码器尚未选定，因此不提前填写其身份。
- tuple：event、round、output、adapter、encoder、backend、width、height、fps、bit_depth、hdr、accepted、stage、bitrate_bps。
- end：event、round、output、adapter、encoder、backend、count、complete、baseline。

output 为实际 DXGI GDI 输出名，adapter 为实际 adapter LUID 的 `HighPart:LowPart`。tuple 的 accepted=true 要求 session 创建、实际尺寸/率检查、图像转换和 IDR 验证完成，stage=idr；失败阶段为 display/identity/device/configure/convert/idr/deadline/configuration。测试不能测到的身份保留空值，不能发布为支持。

`OREACH_STREAM_CONFIG_V1`：

- begin / failed：event、round、revision。
- configured：event、round、revision、output、adapter、encoder、backend、width、height、fps、fps_num、fps_den、bitrate_bps、bit_depth、hdr、stage=session_created。

实际流的异步和同步 session 创建点使用同一观察包装。AVCodec 从成功 session 的 AVCodecContext 读宽高、framerate、bit_rate；NVENC 在 SDK 和输入/输出资源全部创建后保存 initialize/config 的实际参数。revision 在当前进程单调增加，重新创建编码 session 会生成新 revision；不是冻结媒体 DTO 的 stream revision。配置观察需要匹配本轮模式表和 begin/revision，失败会清除旧值。

`bitrate_bps` 是编码器实际目标码率，包含上游 RTSP/FEC/音频/包开销调整、max_bitrate 及后端参数结果；与客户端网络预算分开。`fps_num/fps_den` 为会话目标率，两个事件都不证明持续吞吐。配置仅出现在 host diagnostics，未进入冻结 v1 DTO、UI Applied 或远端确认交易。

## 来源与验证

补丁采用无上下文 unified diff；应用前要求全部文件精确 before hash，应用后逐文件检查 after hash，拒绝混合/部分应用。`--check` 与已应用检查均可复用。source lock 只同步4个现有受控文件的hash引用；原revision/归档/依赖版本保留。Windows producer 的 BUILD-INFO 记录 integration 与补丁/hash账本 SHA。

本机只允许文件/hash/静态/内存回放。云端先构建 integration2 Sunshine、Windows host crate/harness，再执行：

```text
cargo test --manifest-path engine/Cargo.toml -p oreach-host-windows --target x86_64-pc-windows-msvc
cargo build --manifest-path engine/Cargo.toml -p oreach-host-windows --example windows-host-harness --target x86_64-pc-windows-msvc
python -B tests/media/windows-host/run_lifecycle.py --harness <绝对exe路径> --install <绝对安装根> --output <全新绝对输出目录>
python -B tests/media/windows-host/run_exact_modes.py --harness <绝对exe路径> --install <绝对安装根> --library <绝对公共client库路径> --output <另一全新绝对输出目录>
```

`run_exact_modes` 要求 CI=true：真实30档分别验证8000/2000/14000/20000kbps，其他四档逐项验证；受v1包络拒绝时要求真实校验返回 Unsupported，不能 skip。支持档位必须真实配对、launch重新probe、创建session、核对实际目标码率并收到编码访问单元。保留既有 `run_protocol_os.py` 的30秒默认媒体/输入回归；本入口只验配置与访问单元，不声称平台呈现或120吞吐。
