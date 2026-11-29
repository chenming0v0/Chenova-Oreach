# Windows 媒体实现来源与许可

原生目录采用 GPL-3.0-only，源自 Moonlight Qt 的实现保留该许可；完整原版 GPLv3 位于本目录 `LICENSE.GPL-3.0`。独立 Rust 包装、Kotlin 托管与 Python 验证工具采用 AGPL-3.0-only。每个文件有 SPDX 标识。原生文件是裁掉 Qt Session/UI 后的适配实现，并非未修改的 Moonlight Qt 文件。

参考根：moonlight-stream/moonlight-qt，固定 revision `a85f933ed0bcdefd47e70719a3b8d2f98b840897`。原作者归 Moonlight Qt contributors；被参考的源文件没有单独的文件级 copyright 文案，仓库 GPLv3 正文保持原样。`sources.json` 记录逐文件 SHA-256 和本模块导出符号。

| 本地文件 | 上游源与使用内容 |
|---|---|
| `native/decoder_ffmpeg.{h,cpp}` | `app/streaming/video/ffmpeg.{h,cpp}`：低延迟、slice threading、FFmpeg send/receive、硬件像素格式枚举。重写有界线程队列与 COPY_OPAQUE 元数据关联，正确重试 send EAGAIN。 |
| `native/renderer_sdl.{h,cpp}` | `app/streaming/video/ffmpeg-renderers/sdlvid.cpp`：YUV/NV12 格式选择、SDL 纹理上传、swscale 回退与宽高比。新增真实渲染目标读回与呈现事件。 |
| `native/renderer_d3d11.{h,cpp}` | `app/streaming/video/ffmpeg-renderers/d3d11va.cpp`：D3D11 设备、窗口关联和成功呈现原则；本实现采用 FFmpeg D3D11VA copyback、BGRA 上传及独立 swapchain，非零拷贝路径。 |
| `native/audio_opus.{h,cpp}` | `app/streaming/audio/renderers/sdlaud.cpp`：SDL 浮点音频设备配置、低延迟有界缓存。改为设备回调消费计数，静音不打开设备。 |
| `native/video_pipeline.cpp`、`native/window_input.cpp` | `app/streaming/session.cpp`：独立事件循环、焦点及停止原则；具体输入 JSON 消费任务45合同，协议与 LiSend 实现在任务51。 |
| `native/h264_probe.h` | `app/streaming/video/ffmpeg_videosamples.cpp` 第7–14行 720p H.264 测试 AU 原始字节。只改声明名称、namespace 与说明。样本 SHA-256：`88574f0944de7261ceefe37cf35ad16be975f61264ff8ff542b5116f0bbd9ede`。 |

实现时只读核对 SDL2 `5d249570393f7a37e037abf22cd6012a4cc56a71` 的 `SDL_windowswindow.c`、`SDL_windowsevents.c`、`SDL_render.c`、`SDL_render_d3d11.c` 与 `SDL_video.h`：foreign window 不销毁壳 HWND，原窗口过程继续收消息；SDL2 D3D11 renderer 不透出 occluded，因此本模块 D3D11 路径自己检查 Present HRESULT。未修改或复制这些 SDL 文件。

依赖精确 revision/hash 见 `tests/media/windows-client/dependencies.json`，与46锁一致：FFmpeg `946fcce07b6dcd0331c8cc609192aeff5e1924f8`；SDL2 2.32.10；Opus 1.6.1。SDL2 为 Zlib，Opus 为 BSD-3-Clause；FFmpeg 采用实际构建配置产生的 GPL 许可，不宣称所有配置都是 LGPL。源码包与 SBOM 由构建 owner 纳入实际链接的版本、编译选项、UCRT64 runtime 对应许可及本目录来源映射，不启用 FFmpeg nonfree。

GPL/AGPL 组合发行沿项目已有许可方案；本模块不加入 Qt runtime 或第二份 common-c。
