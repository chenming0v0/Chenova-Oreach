# Windows Moonlight 媒体来源与接线

视频采用 Moonlight Qt `a85f933ed0bcdefd47e70719a3b8d2f98b840897` 的原始 FFmpeg 解码器、D3D11VA/DXVA2/SDL renderer、SwFrameMapper、GenericHwAccelRenderer、Windows pacer、带宽统计和测试样本。`vendor/moonlight-qt/` 每个文件与固定归档逐字节一致，完整清单和 SHA-256 位于 `sources.json`。归档 SHA-256 为 `71a912104daf4c9a35ec85dfb40f0af215051d9c229f4cb0d3d45fc35a405cc7`。本目录 `.gitattributes` 禁止 Git 转换 vendor 换行或二进制字节。

Moonlight Qt contributors 的 GPLv3 正文保存在 `LICENSE.GPL-3.0` 与 `vendor/moonlight-qt/LICENSE`。其随附的 `h264bitstream` 保留作者版权头及 LGPL-2.1-or-later 正文，原始 `.c/.h` 直接编译。五个 `d3d11_*.fxc` 原始文件完整收录，构建时只转换为等价字节数组嵌入 DLL，不需要 shader 编译器或外部资源目录。

`vendor/moonlight-common-c/` 仅包含 `b618ef257573b49d779ed8bf47ff1f46deca7154` 的原始 `src/Limelight.h` 与 `LICENSE.txt`，GPL-3.0-only。不构建或链接另一份网络 common-c。`compat/Limelight.h` 将实际使用的九个 Li 接口改为 DLL 内部桥符号，避免与 `engine/media-client` 的网络实例混用。

## 自有适配层

| 文件 | 职责 |
|---|---|
| `native/moonlight_video.{h,cpp}` | 冻结 sink ABI 到上游 decoder 初始化、SDL 窗口事件、设备重建和退出 join。 |
| `native/moonlight_bridge.{h,cpp}` | ABI submit 与上游 pull API 同步交接，完整 AU 复制、原始 NAL 边界恢复、帧完成、IDR 请求、64 位帧号/PTS 和事件统计。 |
| `native/upstream_*.cpp` | 包含原始源码；局部宏仅挂接 FFmpeg 实际返回值、SDL Present 和 D3D Present/PresentEx 的观察函数。 |
| `native/moonlight_observer.{h,cpp}` | 实际 render target 读回与提交成功计数；不实现解码、纹理上传或渲染调度。 |
| `native/window_surface.{h,cpp}` | 包装壳 HWND 与按上游缩放规则提供输入矩形。 |
| `compat/qt_types.h` 及同名入口 | 实现已用到的字符串、容器、互斥锁和条件变量签名；不链接 Qt。 |
| `compat/streaming/**`、`compat/utils.h` | Session、禁用的位图 overlay、几何/刷新率与环境变量适配。UI 通过 ABI 接收统计。 |
| `compat/d3d_guids.h` | 将 MinGW 已提供的 AV1 DXVA GUID 映射到 Windows SDK 的 D3D11 名称。 |
| `cmake/embed_shaders.cmake`、`compat/path.h` | 从已锁定 shader 文件生成 `Path::readDataFile` 的内置资源。 |
| `native/capabilities.cpp` | 用上游 test-only decoder 和 renderer 自检，公布当前 H.264 SDR 接入能力。 |

帧提交等待上游 `LiCompleteVideoFrame`，DR_NEED_IDR 转成冻结 ABI 返回值；异步 `LiRequestIdrFrame` 发 IDR_REQUESTED，由已有 media-client 事件处理器执行真实网络请求。停止先唤醒，再销毁并 join 上游解码线程和 pacer，随后完成未消费的 ABI 输入，最后销毁桥。自有代码不保留压缩队列超时、epoch 或丢帧恢复策略。

FFmpeg `avcodec_receive_frame` 成功时发 FRAME_DECODED；元数据经 `AVFrame::opaque_ref` 跟随 pacer。SDL Present 正常完成且窗口可见、或 D3D Present 返回 S_OK 时发 FRAME_PRESENTED。pacer 释放未呈现帧时计丢帧。观察层在真实提交前读取目标，绝不以解码输出像素替代 render-target 证据。帧率与尺寸的未知上限用底层 int 表达范围表示，真实格式由上游初始化验证。

冻结 v1 sink 不传递 RTT、带外 HDR mastering metadata，因此这两个查询返回不可用；HDR 状态可由帧标志传递，上游仍保留码流元数据。本次正式能力继续公布 H.264 SDR 8-bit；HEVC/AV1/HDR 的能力扩展需后续独立接入和云端验收。

`audio_opus.*` 功能保留原实现，参考上游 `app/streaming/audio/renderers/sdlaud.cpp`；`window_input.*` 保留键盘、鼠标、焦点释放与 JSON 语义，只更换几何依赖。原生适配层为 GPL-3.0-only，Rust 包装与 Python 校验为 AGPL-3.0-only。FFmpeg/SDL2/Opus 固定依赖见 `tests/media/windows-client/dependencies.json`，发行必须包含实际构建的许可、源码与 SBOM；不启用 FFmpeg nonfree。

## 验证

本机仅运行 `check_static.py`、`check_moonlight.py` 和临时 Python 文件夹具，不运行编译器、媒体程序、应用或驱动。真正编译、DLL imports、播放、读回、窗口变化、二次连接和退出由主代理在 GitHub `media-control2` 中执行。云端要求见 `tests/media/windows-client/README.md`。
