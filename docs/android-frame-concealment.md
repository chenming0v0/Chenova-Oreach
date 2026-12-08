# Android 控制端弱网画面补偿

支持 GLES 3.1 和外部视频纹理的设备使用 MediaCodec → SurfaceTexture → EGL 输出。每张解码纹理在显示前取出精确票据，绑定远端帧号和 PTS。真实画面优先显示，补帧只填短暂缺口。

## 画面生成

运动估计继续使用 [SmoothMotion](https://github.com/Ivorisnoob/smoothmotion-android/tree/5fd0adbf2a4e8f169e0a63fdeae2444e00ef0e6d) 的双向亮度金字塔块匹配与向量中值滤波。原许可证和署名位于 APK 的 `assets/licenses/smoothmotion/`。

Oreach 的生成阶段分为两步：

1. 在小尺寸映射图上，把运动矢量反求到当前真帧的源坐标。采用边缘约束插值、正反向一致性、映射残差和历史速度一致性判断。移动前缘尝试相邻块的运动；露出区域只采用上一真帧中匹配可信的静止背景。
2. 按显示尺寸从真实颜色纹理取像素，以像素级匹配误差保护文字和细线。复杂运动、场景切换和匹配不可靠的区域保留真实画面。

生成路径没有 PixelCopy、glReadPixels 或逐张 Bitmap 分配。两张历史颜色纹理按实际 Surface 尺寸与视频尺寸中的较小者保存；运动场分辨率可以降低，颜色输出仍使用显示尺寸的真实纹理。

## 时间与计算预算

- 远端 PTS 从同一张纹理的票据取得，不使用最新提交帧或回调到达时间替代。SurfaceTexture 跳帧或重复通知不会错配历史样本。
- 平稳播放约每 80 毫秒保留历史纹理；缺帧后根据计算耗时调整采样间隔。运动搜索只在缺帧时执行。
- 从长边 160 像素的运动估计开始，持续低耗时后逐级升到 240、320；单次 GPU 工作超过 10 毫秒立即降档，最低档仍超预算时暂停 3 秒，连续三次超预算则把显示交回解码器直出。最低档输出最多约 30 次/秒，其余最多约 60 次/秒。
- GPU 计时优先使用 `EXT_disjoint_timer_query`；缺少扩展时使用非阻塞完成栅栏的耗时上界。真实画面到达不会取消完成查询，避免把空闲间隔误算成 GPU 耗时。
- 省电模式或 Android 10+ 的中度及以上温度状态直接把显示交回解码器，本次会话停止额外 GPU 合成。
- 连续样本复用亮度金字塔，历史矢量按实际 PTS 间隔缩放；采样断续、尺寸变化、切流或解码器恢复时清空历史。
- 预测逐渐减速，期限由源帧间隔、样本间隔和 100 毫秒硬上限共同决定。截止后重绘最后真帧，新真帧到达时立即接管。

## 生命周期与统计

EGL 和计算着色器初始化失败时，连接直接使用原 MediaCodec Surface 输出。运行中的计算失败会停止补帧；显示管线失败时先释放 EGL 对显示 Surface 的占用，再通过 `setOutputSurface` 交回解码器。关闭视图时先停止解码输出，再释放纹理。

真帧计数只接收有票据的真实解码画面；生成画面不增加 `frames_presented`。纹理路径的输出时间是 EGL 成功提交给合成器的时间，并非面板扫描完成时间；直出路径继续使用 `OnFrameRenderedListener`。

## 验证

- `GapTimingTest`、`GapBudgetTest` 检查预测截止、单调减速、计算降档和恢复；`VideoFrameTicketsTest` 在 JVM 上运行生产票据注册表，检查跳帧、缺票据与代次切换。
- `VideoFrameFeedDeviceTest` 检查跳帧、重复通知、缺失票据和解码器代次隔离。
- `GapMotionDeviceTest` 在安卓离屏 EGL 上运行生产搜索及生成代码，检查平移、静止与切屏。
- `tests/media/android-client/framegen_check.py` 使用本机已有 ANGLE 库离屏执行生产 GLSL，比较整幅平移、局部窗口移动、静止文字和切屏；旧版生成着色器使用相同的运动场作为对照。示例：`python framegen_check.py --angle-directory <已有 libEGL.dll 与 libGLESv2.dll 所在目录> --output <报告目录>`。运行目录使用仓库主检出，产物写到 scratch。

持续丢包期间的真帧恢复见[视频丢包恢复](video-loss-recovery.md)。

本次离屏对照使用 Windows 上已有 ANGLE Vulkan / AMD Radeon Graphics，160×96 合成样本：

| 用例 | 保持真帧的平均绝对误差 | 旧版生成器 | 新生成器 |
| --- | ---: | ---: | ---: |
| 匀速纹理平移 | 37.354 | — | 0.244 |
| 局部窗口移动 | 39.095 | 16.890 | 16.157 |

静止纹理、静止文字和黑白切屏保持精确像素结果。表格验证算法结果，不用于推算安卓手表的帧率或温度；目标设备上的 MediaCodec 纹理切换与持续性能仍需真机验证。
