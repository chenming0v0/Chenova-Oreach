# Windows 虚拟显示组件（任务77/84）

该目录提供独立 Windows x64 C++17 helper、VirtualDrivers 固定原始源码、官方包审计和专用云端构建/设备验收入口。helper 使用真实 Windows 显示与软件设备 API，供 Oreach 的受控 Sunshine host 选择新增扩展屏。真实云端首跑发现的构建问题已修复于源码，UMDF/PnP 签名策略已核实；修复后云端编译、实际安装和媒体闭环待验。

## 固定来源和许可

选用 [VirtualDrivers/Virtual-Display-Driver 24.12.24](https://github.com/VirtualDrivers/Virtual-Display-Driver/releases/tag/24.12.24)，commit `b07c8cc80c95042a8b5a1a97e67c8e4a51ab8c10`。`source-manifest.json` 固定完整源码 ZIP、逐文件 hash、官方 x64 driver-only ZIP 和每个成员 hash。完整未改写源码已在 `upstream/virtual-display-driver-b07c8cc.zip`，保留原始 UTF-16/CRLF INF。归档没有 gitlink。

官方仓库声明 MIT，版权全文在 `licenses/VirtualDrivers-MIT.txt`。驱动保留 Microsoft 样例版权，Microsoft 对应样例仓为 MS-PL，另保留 `licenses/Microsoft-MS-PL.txt`；这项来源许可及官方二进制对应源码证明仍需澄清，SPDX concluded 为 `NOASSERTION`，正式再分发门槛保持关闭。自有 helper/CI 为 AGPL-3.0-only，全文在 `LICENSE`。Issue 草稿在 `docs/UPSTREAM-ISSUES.md`，未向外发送。

原包 DLL、CAT 的 CMS 中提取到 SignPath Foundation 证书，SHA-256 为 `69dfd3e1cbd49f039463edfe4c0d876c1dc7fdcd3aef08700a41355dc6c15fdb`。`audit/official-package.json` 是静态证书提取证据；Windows 信任链、吊销/时间戳策略、CAT 成员和安装结果由云端脚本产生。重建 DLL 和新生成的未签名 CAT 单列 `unsigned/NOT-INSTALLABLE.txt`，不能复制官方 CAT 给重建 DLL，也不以自签名冒充发行签名。

## Helper 接口

管理员启动，要求正常交互桌面、至少一个现有活动显示器、已通过原包核验并暂存的固定驱动。首次枚举后再次核对系统绑定的 OEM INF 和 `System32/drivers/UMDF/MttVDD.dll` 的固定 hash，拒绝系统选中的其他版本。每台机器只支持一个本组件会话；已有 MttVDD 设备时返回冲突。原因是该版本的设置、管道和内部处理线程有全局共享，不能安全地与现有实例并行。组件不修改上游配置文件或注册表，模式来自驱动实际枚举。首次可选 `800×600 @30Hz`；只有实际存在的模式才会成功。

```text
oreach-vdd.exe list
oreach-vdd.exe modes \\.\DISPLAY4
oreach-vdd.exe lease C:\PrivateAppData\virtual-display 800 600 30
oreach-vdd.exe super C:\PrivateAppData\virtual-display 1280 720 30
oreach-vdd.exe recover C:\PrivateAppData\virtual-display
```

`lease` 是常驻进程。stdin 每行一个命令：`status`、`modes`、`resize 1920 1080 60`、`stop`。stdin EOF 等同 stop。stdout 为每行一个 UTF-8 JSON；失败包含 `state=failed`、`stage`、`win32_code`。设备建立和拓扑验证完成才发送 `state=active`，其中：

- `display.display_id`：真实 GDI 名称，直接传现有 `HostOptions.display_id`。
- `display.monitor_device_path`、`adapter_device_path`、`adapter_luid`、`target_id`：系统枚举的身份，不用友好名称猜屏。
- `display.x/y/width/height/rotation_degrees/scale_milli/refresh_*`：实际屏幕几何与刷新率。
- `restore_handle`：随机会话 token；不是 Win32 指针，也不能从远端请求恢复任意目录。
- `device_instance_id`：本次 `SWD\OreachVdd77\…` 软件设备，仅关闭自己的句柄撤销。

`Session` 在更改前落盘 `restore.bin`，持有系统级互斥锁；软件设备是 `SWDeviceLifetimeHandle`。正常退出先关闭自己的设备，再核对可用目标集合并恢复原活动拓扑。临时扩展不写 Windows 持久显示数据库，不强制主屏、不允许系统偷偷调整其他屏的模式。客户端断线由上层关闭 stdin；进程崩溃时 OS 关闭设备句柄，下次同用户/同启动周期调用 `recover`。物理热插拔、外部改布局、重启导致 LUID 改变时会保留恢复记录并返回冲突，避免用过期记录覆盖用户设置。恢复失败不能当作 Closed。

选择刷新率当前使用 Win32 实际枚举的整数 Hz；不声明 59.94 等分数刷新率或 HDR。当前 host 的软件编码上限是 1280×720/30fps，helper 支持更大模式不等于 host 已支持该模式。

## 构建和验证

仅在 GitHub 云端执行以下构建/设备命令。`build.ps1` 和设备测试含云端检查，拒绝 `hei1491`。CMake 工程供云端构建，不在当前电脑运行。

```powershell
python virtual-display/ci/inputs.py --output "$env:RUNNER_TEMP/vdd77"
./virtual-display/ci/build.ps1 -Target helper -Output "$env:RUNNER_TEMP/vdd77"
./virtual-display/ci/build.ps1 -Target driver -Output "$env:RUNNER_TEMP/vdd77"
./virtual-display/ci/install-test.ps1 -InputRoot "$env:RUNNER_TEMP/vdd77" -HelperRoot "$env:RUNNER_TEMP/vdd77" -Output "$env:RUNNER_TEMP/vdd77-device"
```

驱动重建使用原始 `Driver.cpp`、`Driver.h`、`Trace.h`、`AdapterOption.h`，固定 Microsoft NuGet SDK/WDK `10.0.26100.2454`（内部 kit `10.0.26100.0`）、UMDF2.25、IddCx1.10，不改驱动实现。`ci/driver-build/CMakeLists.txt` 替代上游工程中开发者 Downloads 路径、全机 WDK 安装和自动签名配置；显式链接微软官方 WDF/IddCx stub，并核验 `FxDriverEntryUm` 导出。任务84保留 GUID 声明和输入路径归一修复，并纠正固定 SDK x64 NuGet 的库目录；修复后的构建待云端重跑。SDK/WDK 三个原始包已逐个下载/hash审计，版本和 hash 在 `ci/toolchain.lock.json`；工具链本体不放入发行源码包。

专用 workflow：`.github/workflows/virtual-display-control2.yml`。`helper` 与 `driver` 分别构建；`driver` 做 PE/INF、Authenticode、CAT `/pa` 与 INF/DLL 成员核验。固定包为 UMDF/IddCx 用户模式驱动，`/kp` 保留为非适用的内核策略诊断。签名核验不等于实际安装通过，具体依据和失败处理见 [SIGNING-POLICY.md](docs/SIGNING-POLICY.md)。

`device_test=true` 直接使用真正 GitHub-hosted `windows-2022`，读取 Actions 内置环境和真实桌面，不需要自托管标签、仓库云端变量或手写证明文件。安装前记录管理员/session、系统版本、Secure Boot 原始状态、启动策略；拒绝 testsigning/nointegritychecks，实际调用 helper 枚举活动显示。要求没有既有 MttVDD 设备或暂存包。原包签名、系统安装、加载或图形能力拒绝均保留真实失败。

主代理提交修复后执行：

```text
gh workflow run virtual-display-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev -f device_test=true
```

设备用例：暂存官方驱动 → helper 实际绑定 → 原有屏幕不变且多一个独立 source → 两屏不同随机色块窗口 → DXGI Desktop Duplication 匹配像素并存 BMP → 支持模式切换/无效模式拒绝 → EOF移除恢复 → 再创建/强制终止/recover → 删除本次 OEM INF。所有操作保存完整输出、设备身份、拓扑 JSON、签名详情、Code Integrity/UMDF 事件和 setupapi 日志；acceptance 读取同 run/attempt/SHA 的实际证据与 BMP/hash，缺证据失败。默认不请求设备时 `acceptance` 明确失败/待验，helper 的构建状态仍可独立查看。

本机允许：`python virtual-display/ci/check-static.py --scratch <任务临时目录>` 进行文本/归档静态检查；`inputs.py --static --package <原始ZIP>` 做字节级校验。禁止执行 helper、像素测试、构建或安装脚本。

## 后续装配

内置虚拟显示资源的 Windows 安装器按整机安装，自动把固定的签名驱动暂存到 Windows 驱动库。安装后的启动器在打开客户端时由 Windows 请求管理员权限。客户端启动时检查安装登记、文件签名并尝试恢复上一次留下的显示布局。连接期间的虚拟显示 helper 继承客户端权限，切屏和恢复不请求提权。

就绪后，已认证的账号设备会话可从控制端「显示」页启用超级屏或切回普通显示器。缺少活动输出时，同类会话可在采集前启动超级屏。超级屏把本次虚拟输出设为唯一活动显示器，结束或切回普通显示器时恢复会话前记录的布局。实际安装、显示模式和客户端首帧由设备验收确认。

准备包含签名资源的预览版时，用 `scripts/windows-stage.py --virtual-display-assets <目录>` 暂存 `oreach-vdd.exe` 和 `official-driver/`，再用 `scripts/windows-vdd-installer.py` 从应用镜像生成整机安装器。正式再分发遵循 `source-manifest.json` 中的 `production_installable`。便携版没有整机安装登记，只开放普通远控。
