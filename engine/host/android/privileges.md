# Android 特权管理与远程输入

入口为“我的 → 特权管理”，也可从设置进入。页面根据本机检测状态展示普通无障碍、Root、Shizuku、Dhizuku，未检测到的方式折叠在“添加其他授权方式”。选择立即保存，授权由用户另行触发；授权动作使用固定接口。

| 用户选择 | 输入执行方式 | 准备条件 |
| --- | --- | --- |
| 普通无障碍 | 原有手势、返回/主页及普通编辑节点文本操作 | 系统无障碍服务连接 |
| Root | 独立 libsu RootService → 受限输入 AIDL | 用户授予 Root，服务探测通过 |
| Shizuku | 官方 UserService → 受限输入 AIDL | Shizuku 13+ 已启动并授权，输入权限探测通过 |
| Dhizuku | 查询设备所有者策略，正式输入使用无障碍 | Dhizuku 授权、策略允许本应用、系统无障碍连接 |

Root/Shizuku 提供多指、键盘按下抬起及修饰键、鼠标左键触摸模拟和滚轮；中键主页、右键返回。它们不依赖无障碍；中文和 emoji 通过严格 UTF-8 解码、平台剪贴板写入和 KEYCODE_PASTE 提交。目标输入框需要支持 Android 粘贴；远程文本会成为当前剪贴板内容。选定来源失效时停止该会话，页面给出恢复入口。

`AndroidPrivilegeManager` 管理选择与状态；`HostInputRouter` 固定每次会话输入后端。Shizuku 和 Root 共用显式 UID、owner Binder、媒体 ID、generation、几何 revision 校验及单线程有界队列。连续移动可合并，按下/抬起/取消保序。正常关闭标记 retiring，死亡回调不误判；释放被系统拒绝时保留错误并继续回收采集资源。

Dhizuku 的已确认策略与刷新中的 UI 状态独立保存；仍存活的绑定在重新查询时不会使新会话误判为仅观看。失败、撤权和断开立即清除已确认状态。设备策略接口只查询及追加本应用的允许列表条目，保留其他包，不改变无限制列表。

## 无障碍自动恢复

用户开启开关后，常驻前台服务监听启用列表、亮屏/解锁并周期检查本应用连接。缺少启用项时恢复；已启用但未绑定时先等待系统，再移除/重新加入本组件。恢复失败有退避，停止守护不关闭已有无障碍，重绑中停止会补回暂时移除的本组件。

写入安全设置需一次独立授权，提供 Root/Shizuku 授权按钮以及当前安装包的 ADB 命令复制入口。服务只增删自己的组件，每次写前重新读取列表。开机/更新后按用户开关尝试恢复，系统限制后台启动时引导打开应用。通知和页面均提供停止入口。

## 特权截屏

Root/Shizuku 使用同一特权进程的独立截屏 Binder，将应用 MediaCodec 的 Surface 交给系统显示镜像。优先调用 DisplayManager 的默认显示镜像接口，旧系统使用 SurfaceControl 的居中等比投影；后者与输入坐标使用相同的黑边映射。旋转和流参数变更沿现有 capture 的暂停、替换 Surface、发布几何流程执行。

每个 Binder 调用核对应用 UID 和 owner 存活；进程死亡、通知停止、会话撤销都会关闭镜像和音频。共享期间保持可见通知和停止操作。连接开始时发送系统唤醒键点亮屏幕，锁屏仍遵守设备规则。特权镜像不申请 MediaProjection token，不改变受保护窗口的遮挡。

系统音频在 Android 12+ 的特权进程中使用 REMOTE_SUBMIX，实际 AudioRecord 启动成功后才发布 stereo 能力；探测失败或旧系统以 muted 协商。普通无障碍及 Dhizuku 路径继续使用 MediaProjection 与原有播放音频捕获。

## 后台接收连接

特权管理页提供“后台接收连接”开关，默认关闭。开启后，Application 持有唯一 UiRuntime，保留现有账号与 Tailscale 观察任务；关闭界面后由可见的连接前台服务继续接收。开机和安装更新后根据已保存开关尝试恢复。通知停止会关闭持久开关并停止当前连接。

Root/Shizuku 已就绪时，认证后的连接可自动开始特权共享。ADB 方式启动的 Shizuku 在手机重启后仍需重新启动；Dhizuku 和普通无障碍每次共享仍需系统录屏确认。系统禁止后台启动或通知/局域网权限不足时，页面说明原因并引导打开应用恢复。

## 验证

本轮复用主检出的 Gradle 缓存，编译 wt 源码并将输出留在主检出。输入队列、UTF-8、触点/键盘释放、默认显示映射及原有缩放/键盘逻辑使用针对性的 JVM 回归。104 项相关 JVM 回归全部通过；两个使用实际桥接源码的旋转与重配交错复现通过。debug Kotlin/Java/AIDL 与 instrumentation 源码、release R8 编译均通过，Compose 页面完成离屏检查。Android/Windows 原生库由已有发行构建重编。

本机没有连接 Android 测试设备；Root/Shizuku/Dhizuku 实际授权、厂商后台恢复与双机串流需要在目标手机验收。

接口参考：[scrcpy 显示镜像](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/video/ScreenCapture.java)、[scrcpy 系统音频](https://github.com/Genymobile/scrcpy/blob/master/server/src/main/java/com/genymobile/scrcpy/audio/AudioDirectCapture.java)、[Android 前台服务](https://developer.android.com/develop/background-work/services/fgs/service-types)。本项目实现为 Kotlin 的会话专用 Binder 适配，不运行外部 scrcpy 服务。
