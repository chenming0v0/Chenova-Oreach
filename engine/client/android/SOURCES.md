# Android Moonlight 解码来源与接线

## 固定上游（任务225）

仓库 https://github.com/moonlight-stream/moonlight-android ，revision
`b48494cb96bff23d8886c4775cc4f39a1075495d`。归档 URL、文件大小和本地扩展记录在
`vendor/moonlight-android/manifest.json`。

`MediaCodecDecoderRenderer.java` 增加可覆盖的 `renderOutputBuffer` 出口，默认仍调用上游的
`releaseOutputBuffer`。其余文件保留上游原文：

- `LICENSE.txt`
- `app/src/main/java/com/limelight/LimeLog.java`
- `app/src/main/java/com/limelight/nvstream/av/video/VideoDecoderRenderer.java`
- `app/src/main/java/com/limelight/binding/video/MediaCodecDecoderRenderer.java`
- `app/src/main/java/com/limelight/binding/video/MediaCodecHelper.java`
- `app/src/main/java/com/limelight/binding/video/VideoStats.java`
- `app/src/main/java/com/limelight/binding/video/CrashListener.java`
- `app/src/main/java/com/limelight/binding/video/PerfOverlayListener.java`

版权归 Moonlight Android 原作者及贡献者，GPL-3.0；原许可证同时保留为
`LICENSE.GPL-3.0`。自研 `CodecDecoder.java`、`AvcAccessUnit.java`、`CodecSelector.java`
已经删除。实际配置、选码、SPS/JCodec处理、恢复、输入/输出与帧调度执行上述上游源码。

## 实施与接线

1. `NativeBridge` 的构造器、JNI 可见方法、事件5/6/8/9/10/11、C sink表和冻结头文件保持兼容。
   能力查询移到 `NativeBridge.capabilities()`，委托 `MoonlightCapabilities` 调用上游 Helper。
2. `AnnexBUnits` 同步复制借用的 ByteBuffer，只识别 Annex-B 起始码和 NAL 类型。
   SPS/PPS各自调用 `submitDecodeUnit`，其余 NAL（含AUD、SEI、多slice）合并成一个PICDATA。
   参数集、NAL header、payload及转义字节在胶水中不改写；SPS策略由原上游/JCodec执行。
3. `MoonlightDecoder` 只负责sink生命周期、错误码/needIdr、调用序列及显式forced_codec选项。
   `MoonlightRenderer` 继承上游解码实现，补充直出的 `OnFrameRenderedListener`、纹理输出回执和原始 frame/PTS 票据。
   输入帧号按上游32位表示传入，同时票据保留sink完整64位frame/PTS。入队/接收时钟取本地uptime，
   因现有Java提交签名未传递ABI中的网络接收时钟；原始PTS不作为本地延迟计时。
4. 上游没有公开codec、输出计数和规范化PTS；`MoonlightAccess`集中读取固定revision的私有字段。
   仅显式诊断选码临时修改Helper既有preferredDecoders列表，构造后还原，并与能力查询串行化。
   `moonlight-rules.pro`防止R8改名/删除这些字段。更换上游时必须重新检查字段、统计和生命周期。
5. `DecoderInitializationProvider`在主线程保存真实application Context并构造轻量Activity适配，
   由解码模块debug/release manifest源集装配。debug清单保留原有两个云端测试Activity。
   `DecoderPlatform`提供实际Context/WindowManager和借用Surface的SurfaceHolder，不创建窗口，
   不释放registry的Surface。配置固定低延迟模式；上游Choreographer代码原样保留，balanced模式未启用。
   `DecoderEnvironment`在临时EGL上下文读取真实GL_RENDERER并恢复调用方原上下文，供Helper设备策略使用。
6. `compat/`只提供上游实际依赖的配置、常量和应用资源/BuildConfig映射。
   R.perf_overlay资源来自固定上游，性能浮层关闭；未接入RTT查询会明确抛错，不提供假数据。
7. stop先无锁通知上游取消，解除阻塞输入；detach在Surface销毁前等待输入适配与上游输出线程退出，
   并关闭回调。cleanup释放上游codec并join回调线程。setup失败、未start、重复cleanup均有对应路径。

## 统计语义

- `frames_received`：sink收到的AU数。
- 事件5：真实呈现回调证实该帧已完成解码，携带原始frame/PTS；上游不暴露逐帧dequeue扩展点，
  因此未呈现的已解码丢帧不会产生事件5。
- 事件6 / `frames_presented`：直出路径使用 OnFrameRenderedListener；纹理路径在真实解码画面成功提交 EGL 后回报。后者的时钟表示合成器接收提交，并非面板扫描完成。两种路径均保留原始 PTS，生成帧不增加此计数。
- 事件8 / `frames_decoded`：上游`numFramesOut`（包括输出循环主动丢弃的已解码帧），
  与已确认呈现帧数取大值，避免跨线程采样暂时落后。submit成功不增加完成计数。
- 事件11和submit返回1：上游DR_NEED_IDR或无效Annex-B AU；停止期间不再请求恢复。
- 事件9：真实setup/submit/上游crash/cleanup错误，不能以空成功回调代替。

## 依赖与云端交付

- Maven `org.jcodec:jcodec:0.2.5` 的许可按来源锁记录为 `BSD-2-Clause AND Apache-2.0`；原始声明文件及 Apache 正文由 source lock/license catalog 校验。实际使用真实H264Utils/SeqParameterSet/VUIParameters。
- Android framework API24+，Java17；Gradle源集包含java、compat、vendor三个目录及上述变体manifest。
- Opus 1.6.1，revision `22244de5a79bd1d6d623c32e72bf1954b56235be`，BSD-3-Clause，仍由既有锁文件管理。
- 原有`AudioOutput.java`参考上游AndroidAudioRenderer；`native/audio_opus.cpp`参考上游callbacks.c，音频逻辑保持不变。
- 不构建Moonlight Android的Activity UI、moonlight-core或额外协议实例；`engine/media-client`保持原样。

静态检查入口见 `tests/media/android-client/README.md`。运行验证遵守超仓测试规则；
纹理生成可用已有 ANGLE 库执行离屏像素对照，安卓设备用例验证 MediaCodec 的纹理票据及生成管线。
最终源码资产和SBOM必须包含上游归档/许可证、vendor manifest、JCodec及Opus许可证。
