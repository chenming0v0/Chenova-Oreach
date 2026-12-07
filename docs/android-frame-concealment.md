# Android 控制端弱网画面补偿

在支持 GLES 3.1 及所需着色器和纹理格式的设备上，安卓播放页会自动对短暂迟到的画面做运动外推。MediaCodec 继续向原 Surface 显示远端画面，手机在其上方绘制可信的运动区域，本地光标位于最上层。

## 运动估计来源

客户端使用 [SmoothMotion](https://github.com/Ivorisnoob/smoothmotion-android/tree/5fd0adbf2a4e8f169e0a63fdeae2444e00ef0e6d) 的 `ComputeMotionEngine` 和 `MotionEngine`。上游以亮度金字塔进行双向块匹配和向量中值滤波，并移植了 [open-svpflow](https://github.com/Z1xus/open-svpflow/tree/a334f02) 的场景分类与匹配质量评估。两者采用 Apache-2.0，原许可证及署名位于 APK 的 `assets/licenses/smoothmotion/`。

Oreach 增加了 `buildExtrapolator`、`extrapolate` 和 `GapWarp.kt`。绘制时将最近一张真实画面沿反向场采样，并用正反向位移的一致性及匹配代价决定叠加透明度。静止、低置信度和切屏区域继续显示原 Surface。

## 时序

后台通过 PixelCopy 取得长边最多 512 像素的真实视频快照。平稳播放时约每 80 毫秒采样一次，观测到跳帧后约每 30 毫秒采样。运动速度取两帧远端 PTS 的差值。手机呈现回调迟到时，完整画面的提交可以唤醒采样，PixelCopy 成功返回的显示画面用于估计运动。

显示间隔超过约一个源帧周期加抖动余量后开始补偿。预测时长取两张快照间隔的两倍与 100 毫秒中的较小值。下一张完整画面提交、会话结束或超过期限时，播放页撤掉叠层。补帧只发生在显示视图，`frames_presented`、关键帧恢复和连接状态仍由原媒体链路更新。

持续丢包期间的真帧恢复见[视频丢包恢复](video-loss-recovery.md)。
