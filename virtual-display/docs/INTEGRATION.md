# 给 engine/FFI/UI owner 的接线建议

以下路径均相对 `Chenova-Oreach/`；任务77没有修改它们。

| 所有者文件 | 现有行为 | 建议补丁 |
|---|---|---|
| `engine/host/windows/src/display.rs:64` | `DisplayInfo.display_id` 使用 GDI 名称；第74行按 adapter 包含 oreach 猜测虚拟屏 | 保留 GDI 选择，新增来自 helper 的本机受信目标登记；以 CCD monitor path/adapter LUID/target ID 匹配当前 lease，赋 `virtual_display=true`，不把所有 MttVDD 都当自己的屏 |
| `engine/host/windows/src/config.rs:129` | `output_name` 已采用选择后的真实输出，`dd_configuration_option=disabled` | 继续使用 helper 返回的 GDI 名称，不增加会改变拓扑的 Sunshine 参数 |
| `engine/host/windows/src/worker.rs:411` | `display::select` 选当前真实显示；第746行起检查显示丢失 | prepare 前创建虚拟屏 lease；只有 active + 实际重枚举成功才能调用原 prepare；显示丢失沿原有 stop 处理 |
| `engine/ffi/src/assembly/windows.rs:64` | 创建 WindowsHost 和 route | 增加由可信本机路径构造的 VirtualDisplayLease owner；常驻 helper 必须由 engine 持有 stdin/stdout/进程，不能由 UI 持有 |
| `engine/media-api`、`contracts/media-v1.md` | 已冻结媒体 v1，没有副屏 create/resize/remove 操作 | owner 增加独立版本化副屏 DTO/操作，不直接扩写原 ABI struct；设备/安装/恢复只允许本机批准流程，远端请求不能给可执行文件/状态路径 |
| `app/src/commonMain` 和平台壳 | 共享入口控制媒体；平台管理授权 | 共享“手机副屏”入口展示真实可用模式、管理员准备状态、失败原因；平台只走引擎；Windows负责显式管理员启动/安装，Android沿原 Moonlight/MediaCodec |

## 建议的引擎调用序列

1. 仅从随包可信绝对路径启动 helper，先检查原包验证与安装状态。正式应用启动不能重复安装驱动；需要管理员时由显式设置流程处理。当前 `SwDeviceCreate` 需要管理员，普通用户调用应显示实际权限错误。
2. 同一私有应用数据目录先执行 `recover`；恢复冲突进入需处理状态，不删除记录继续创建。状态目录只用于这一个用户，不能设为 `APP_DATA` 根或共享文件夹。
3. 发起 `lease <私有目录> <w> <h> <hz>`，读取第一行；`active` 才能把 `display.display_id` 填入 `HostPrepareRequest.options.display_id`。记录 `restore_handle` 与本地 media_id/generation 的对应关系，不作为远端授权凭据。
4. 沿原有 prepare/pair/launch 管线启动 Sunshine；MediaOffer 的显示几何以 host 重枚举为准。helper 的大分辨率能力不能绕过 host 当前1280×720/30fps限制。
5. 需要 resize 时先停止输入和现有 host 媒体，发 `resize` 并重枚举，再走重新协商/prepare；现有媒体 v1 尚无热切换几何合同，不能静默更改后继续使用旧触摸映射。
6. 关闭顺序：停止接收输入 → 停止并 join Sunshine/route → helper stdin 写 `stop` 或关闭 → 等待 `restored` 和退出码0 → 再发布 Closed。恢复失败保留 busy/错误，可再次 recover；强杀只作为失败退出，不能当恢复成功。
7. 父进程崩溃后 stdin 句柄必须关闭；如果使用 Job Object 强杀 helper，OS会关闭软件设备句柄，下次启动仍先 recover。只将必要管道句柄传给子进程，避免其他进程持有 stdin 写端让 EOF失效。

## 验收边界和必补结果

`device_e2e.py` 验证的是实际 Windows 扩展拓扑、DXGI捕获像素与 helper 生命周期。主代理还需要用本项目的 Sunshine/客户端正式包运行：副屏随机 nonce 经视频到手机截图；手机点击/键盘只改变副屏窗口；主屏窗口不收到事件；断开/重连/授权到期正确释放 helper。当前 host 使用 GDI 名称的补丁与上述 DXGI输出一致时才能确认采集能力，不能用 helper 的 JSON 成功替代实际媒体首帧。
