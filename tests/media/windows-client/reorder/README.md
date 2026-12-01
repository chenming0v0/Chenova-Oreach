# Windows B 帧身份回归

现有 `media-control2.yml` 的 Windows hosted 和音频步骤调用 `scripts/media/cloud_checks.py`，该脚本执行随包 `renderer_smoke.exe` 和 `verify_evidence.py --smoke`。CMake 将旧烟测入口重命名为 `renderer_smoke_original_main`，新入口先执行原有两轮 no-B 测试，再执行本目录回归。原有音频、读回、resize 和首帧/帧数门槛继续执行。无需新增 workflow 或打包清单。`tests/media/windows-client/run_cloud.py` 使用同一 EXE，并暂存配套 FFmpeg/ffprobe。

仅允许真实 GitHub Windows runner 执行 EXE。回归使用随包、按源码锁构建的 FFmpeg/x264/ffprobe，在输出目录内生成 48 帧、640×360、12 FPS、固定两帧 B 帧配置的 H264 Annex-B 流。工具使用宽字符进程路径、ASCII 相对媒体参数，兼容既有中文空格运行目录。

`packets.txt` 记录解码顺序中的 AU 位置与长度，`frames.txt` 由 ffprobe 实际解码并记录呈现顺序中的 packet 位置、长度、帧类型。每个输出必须对应唯一 AU，码流必须包含 B 帧且两种顺序不同。`input.json` 根据这些来源生成明确的 64 位 index（`2^32 + 100 + decode_order`）和 PTS（`2^33 + presentation_order * 1000000 / 12`），不使用 raw Annex-B 缺失的容器时间戳猜测身份。

- `present`：经生产 DLL 的冻结 C ABI setup/start/submit，实际 receive 和 Windows Present 事件必须匹配 ffprobe 呈现顺序；允许 pacer 丢弃部分帧，所有已呈现帧必须唯一、按输出顺序并保留对应 PTS，至少呈现 12 帧且实际出现身份重排。
- `hidden`：隐藏实际 HWND 后提交 12 个 AU，验证已解码但未呈现的帧及 decoder 缓冲尾帧都在 stop/cleanup 后计入 dropped；检查 HWND、销毁句柄和销毁后的回调。
- `bridge`：测试 EXE 直接编译未修改的生产 `moonlight_bridge.cpp`，独立于 DLL 内对象。真实 FFmpeg send/receive 产生 opaque tag，对偶数呈现序号的输出调用两次 `presented` 接点；奇数输出保留一个 AVFrame clone 到 decoder 销毁以后，验证最后一次 unref 才使 dropped 增加一次。此场景的呈现接点调用用于去重验证，实际 Windows Present 由 `present` 场景覆盖。

冻结 sink ABI 没有 EOS/drain，因此回归要求 stop 前仍有 1–3 个缓冲尾帧；最终统计必须满足 `received = unique_presented + dropped`，并与逐帧 decoded/presented 事件一致。进程总超时 180 秒，包含旧两轮烟测；新 sink cleanup 单次小于 10 秒。失败直接使原有 renderer 或 renderer-evidence 步骤失败。

产物位于旧烟测 evidence 的 `reorder/`，包括码流、ffprobe 元数据、输入表、三组原始事件与摘要、工具日志。现有 cloud artifact 清单为这些文件封存 hash；独立入口 inventory 也递归包含新证据。

本机可运行的文本验证：

```text
python -B tests/media/windows-client/reorder/test_verify.py
python -B tests/media/windows-client/check_static.py
```

已下载云端产物的只读验收：

```text
python -B tests/media/windows-client/verify_evidence.py --smoke <renderer-output>
python -B tests/media/windows-client/verify_evidence.py --reorder <renderer-output>/reorder
```

`test_verify.py` 只构造内存元数据和事件，覆盖 FIFO 错配、无 B 帧/无重排、来源位置错误、64 位截断、重复 Present、释放计数错误和清理失败；这些 Python 结果不计作真实 Windows 媒体执行通过。
