# Windows 控制端弱网补帧

Windows 播放页默认启用短时运动补偿。每次出现短暂停帧时，客户端用最近两张已成功呈现的画面估计位移，按远端 PTS 外推，并把可信的移动区域叠加到原视频上。静止文字和匹配不可靠的区域透出原画面。新帧提交、解码器重建或预测到期时，播放页撤下叠层。预测最长持续 100 毫秒，且限于两张样本之间时长的两倍。

## 计算设备

默认设置 `auto` 会依次尝试 AMD 和 NVIDIA 的硬件适配器，同类候选按独立显存从大到小排序，然后尝试其他支持 Direct3D 11 特性级别 11.0 的硬件。驱动创建资源或执行计算失败时，客户端用同一对真帧在下一个设备上重新估计。所有候选用尽后，CPU 接管运动搜索及画面外推。

| `OREACH_FRAMEGEN_BACKEND` | 补帧设备 |
| --- | --- |
| `auto` 或未设置 | 自动选择显卡，最后使用 CPU |
| `amd` | AMD 显卡，最后使用 CPU |
| `nvidia` | NVIDIA 显卡，最后使用 CPU |
| `cpu` | 全程使用 CPU 计算补帧 |

可以在启动应用前设置该环境变量。每次视频会话独立选择设备，日志 `oreach framegen backend=` 后会显示实际使用的显卡名称或 `CPU`。这些选项只控制补帧计算。视频解码继续使用会话的解码选项。

## 来源和验证

CPU 使用项目固定版本 FFmpeg 的 8×8 块亮度差与三步搜索。GPU 着色器移植了相同的搜索次序、代价和边界规则。输出根据双向运动的一致性取样。源码中的 `native/gap/ffmpeg-motion` 包含上游声明与 LGPL-2.1-or-later 许可证。[FFmpeg 上游实现](https://github.com/FFmpeg/FFmpeg/blob/946fcce07b6dcd0331c8cc609192aeff5e1924f8/libavfilter/motion_estimation.c)

独立的离屏验证工具位于 `tests/media/windows-client/gap`。在 Windows 上用 CMake 配置并构建该目录后，执行 `gap_backend_check amd` 或 `gap_backend_check nvidia` 可要求使用对应的真实硬件并与 CPU 的像素结果比较。`gap_backend_check cpu` 检查纯 CPU 路径。三种模式均检查设备故障后的回退。

持续丢包期间的真帧恢复见[视频丢包恢复](video-loss-recovery.md)。
