# Windows 解码身份与低延迟播放回归

现有 `media-control2.yml` 的 Windows hosted 和音频步骤调用 `scripts/media/cloud_checks.py`，该脚本执行随包 `renderer_smoke.exe` 和 `verify_evidence.py --smoke`。CMake 将旧烟测入口重命名为 `renderer_smoke_original_main`，新入口先执行原有两轮测试，再执行本目录回归。原有音频、实际读回、resize 和首帧/帧数门槛继续执行。`tests/media/windows-client/run_cloud.py` 使用同一 EXE，并暂存配套 FFmpeg/ffprobe。

## 两种真实码流合同

回归只允许真正 GitHub Windows runner 运行。随包、按源码锁构建的 FFmpeg/x264/ffprobe 分别生成 48 帧、640×360、12 FPS 的两套 H264 Annex-B 流：

- `reorder/`：固定两帧 B 帧、关闭 B pyramid，验证生产 `moonlight_bridge.cpp` 与真实 FFmpeg 的输出身份重排。必须由 ffprobe 的实际帧输出确认 B 帧、解码/呈现顺序不同。
- `reorder/low-delay/`：无 B 帧、单参考帧，验证完整 Moonlight DLL 的 Windows 呈现和隐藏窗口回收。ffprobe 必须确认 `has_b_frames=0`、`refs=1`，全部 48 帧无重排。

固定 Moonlight 上游 `ffmpeg.cpp` 在无 AVC reference-frame invalidation 的路径启用 SPS fixup，将 `num_ref_frames` 与 `max_dec_frame_buffering` 设为 1。x264 的真实 B 帧至少需要两个 DPB 槽；因此多参考 B 帧用于桥接身份回归，完整播放使用 Sunshine 的低延迟码流合同。此划分保留固定上游源码、生产解码路径与冻结 ABI。测试不能用低延迟码流替代 B 帧回归，也不能把桥接接点测试当作实际 Windows Present。

两套目录分别保存 `stream.txt`、`packets.txt`、`frames.txt`、`input.json` 与编码日志。`stream.txt` 通过 `-count_frames -show_streams` 获取：固定 FFmpeg `946fcce07b` 仅在读取帧时输出 `refs`，其值来自 H264 解码器实际读取的 SPS `ref_frame_count`；单独指定 `-show_streams` 或 `-show_entries` 不会输出该字段。`has_b_frames` 来自流参数 `video_delay`，同时仍须以逐帧 `pict_type` 和顺序验证 B 帧合同。

`packets.txt` 记录解码顺序中的 AU 位置与长度；`frames.txt` 由 ffprobe 实际解码记录呈现顺序中的 packet 来源、帧类型。每个输出对应唯一 AU。输入身份为明确的 64 位 index（`2^32 + 100 + decode_order`）和 PTS（`2^33 + presentation_order * 1000000 / 12`），不使用 raw Annex-B 缺失的容器时间戳猜测身份。`input.json` 标明 `h264-bframe-identity` 或 `moonlight-h264-low-delay` 合同。

## 必需场景

- `bridge`：测试 EXE 直接编译未修改的生产 `moonlight_bridge.cpp`，独立于 DLL 内对象。真实 FFmpeg send/receive 产生 opaque tag，对偶数呈现序号输出调用两次 `presented` 接点；奇数输出保留一个 AVFrame clone 到 decoder 销毁以后，确认最后一次 unref 才使 dropped 增加一次。必须观察实际重排，至少 12 个呈现接点输出；冻结 ABI 没有 EOS，stop 前仍有 1–3 个缓冲尾帧。
- `low-delay/present`：经生产 DLL 冻结 C ABI setup/start/submit，完整解码 48 个 AU，实际 Windows Present 必须对应 ffprobe 身份和 PTS；允许 pacer 丢弃部分呈现，至少呈现 12 帧。空闲重绘不得重复计数。
- `low-delay/hidden`：隐藏实际 HWND 后提交 12 个 AU，完整解码、无实际呈现；stop/cleanup 后每个未呈现输入均计入 dropped。无 B 帧不要求存在重排尾帧。
- `low-delay/restore`：同一个 HWND、注册 owner、video userdata 和 context/generation 完成可见→隐藏→再次可见→stop/cleanup。可见先提交 12 帧并确认实际呈现，隐藏期间继续提交 12 帧并完整解码，Present 计数保持不变；再次显示后再提交 24 次新 64 位身份/PTS 的输入，至少一个新输入必须真正 Present，整个场景至少 12 个唯一呈现。窗口和 sink 只创建一次。

四个场景均要求最终 `received = unique_presented + dropped`，与逐帧 decoded/presented 事件一致。三个完整 sink 场景还要求 cleanup 小于 10 秒、调用者 HWND 保留、已销毁句柄拒绝再用、destroy 后 100 ms 无回调。进程总超时 180 秒包含旧两轮烟测；任一缺项或失败均使 renderer/renderer-evidence 步骤失败。现有 artifact 清单递归封存全部证据 hash。

## 同 sink 恢复证据合同

`restore-events.jsonl` 在同一日志锁下写入 `phase`、`submit`、`submit_result` 和真实 ABI `event`；每条记录都有 `observed_us` 单调观察时间。阶段和提交记录带当前 HWND/owner/video userdata、media_id/wire_media_id/generation、窗口可见性与回调计数快照。该场景固定 context 为 371/371/1；真实事件另保留生产 `monotonic_us`，FRAME_PRESENTED 仍来自完整 DLL 的 SDL/Direct3D 实际 Present 接点。

阶段必须按顺序完整出现：`visible`、`hide_requested`、`hidden`、`hidden_drained`、`show_requested`、`restored`、`idle_begin`、`idle_end`、`stop`、`cleaned`、`destroyed`、`quiet`。`show_requested` 是调用 SW_SHOW 前的隐藏边界，`restored` 在 SW_SHOW 返回并确认可见后记录。显示切换期间出现的旧帧不能算恢复首帧；恢复首帧必须关联 `restored` 之后的实际提交，其生产 Present 时间不得早于该提交及恢复边界。空闲前累计数不满足这项门槛。

提交序号 0–47 分配 `2^32 + 100 + sequence` 和 `2^33 + sequence * 1000000 / 12`，记录 `source_au`、原 offset/size/flags 和 ABI 返回值。正常恢复续送 AU 24–47；实际 IDR_REQUESTED 或 NEED_IDR 才触发从既有 AU 0 重放，后续 AU 连续。复用原有效 IDR 字节与 key flags，仅为本次传输分配新身份/PTS。记录请求、对应重放及首帧；请求后必须有新的真实呈现。初始/隐藏阶段须完整解码，恢复期只允许明确 NEED_IDR 或相邻实际请求中断的在途输出缺失。

`restore.json` 汇总恢复首帧 index/PTS/Present 时间、相对 restored 边界的耗时、IDR 请求与返回次数，以及最终回收结果。验证器要求 stop 阶段产生最终统计，cleaned/join 以后无回调，所有输入在最终 presented/dropped 中结清。耗时仅描述本次固定夹具注入，不能用作网络恢复或 120 FPS 性能结论。

`verify.py` 先执行原三个场景及两套来源的全部门槛，再由 `verify_restore.py` 强制验收新增摘要和阶段日志。361 的历史产物只有原三个场景；读取时会明确报“同 sink 隐藏恢复场景尚未运行或证据缺失”，不补写旧产物。真实 Windows 执行由父代理在上述既有云端入口完成，失败时保留原始阶段/事件诊断。

本机只可运行文本验证：

```text
python -B tests/media/windows-client/reorder/test_verify.py
python -B tests/media/windows-client/check_static.py
```

已下载云端产物的只读验收：

```text
python -B tests/media/windows-client/verify_evidence.py --smoke <renderer-output>
python -B tests/media/windows-client/verify_evidence.py --reorder <renderer-output>/reorder
```

Python 测试保留原 17 项与 16 项必需证据读取门槛，覆盖 FIFO 错配、假 B 帧/无重排、合同混用、refs、64 位身份、重复 Present、释放和清理。新增阶段模型覆盖连续恢复、实际 IDR 请求、NEED_IDR 返回和在途输出中断，以及缺阶段、偷换 handle/context、隐藏新增 Present、旧帧冒充恢复、错误 PTS/时间、伪造 AU/flags 和缺最终回收。新增两项文件也必须存在。模型只验证读取与拒绝逻辑，通过不计为真实 Windows 媒体执行通过。
