# 上游 Issue 草稿（未发送）

## 1. Clarify Microsoft sample provenance and matching source for signed 24.12.24 binaries

Repository: https://github.com/VirtualDrivers/Virtual-Display-Driver

The MIT root license at commit b07c8cc80c95042a8b5a1a97e67c8e4a51ab8c10 states copyright 2024 Virtual Display. `Virtual Display Driver (HDR)/MttVDD/Driver.cpp` retains Microsoft Corporation copyright and sample-derived implementation. Microsoft's Windows-driver-samples repository distributes its indirect-display sample under MS-PL.

Please clarify the original sample revision and licensing of the retained Microsoft implementation, and provide any additional permission/notice required for redistribution of the complete driver. We preserve both notices and currently mark the combined driver license conclusion as NOASSERTION.

Please also confirm the exact source commit, build parameters and dependency/toolchain versions corresponding to `Signed-Driver-v24.12.24-x64.zip` (SHA-256 f93e7ce3d640c83c419b1b72d2c83b2d8e34d83e8b7ba11f3328a40d2da82fa4). Its DLL, INF and CAT are byte-identical to those in the later 25.7.23 x86-named driver-only asset. The INF and PE identify amd64, version 11.30.4.434 dated 12/24/2024.

## 2. Document supported Windows signing policy and transient software-device lifecycle

The official 24.12.24 DLL and CAT contain the SignPath Foundation certificate, SHA-256 69dfd3e1cbd49f039463edfe4c0d876c1dc7fdcd3aef08700a41355dc6c15fdb. GitHub-hosted Windows run 46266005059 verified Authenticode Valid for DLL/CAT and the catalog membership of INF/DLL. Kernel-policy verification failed because the certificate does not chain to a Microsoft root; actual installation has not yet run.

Microsoft documents IDD as UMDF and distinguishes PnP `/pa` verification from kernel-mode `/kp`. Please document supported Windows editions/builds, Secure Boot and App Control conditions, and WHQL status for this user-mode package. Can the official package be staged and instantiated through `SwDeviceCreate` with the existing `MttVDD` hardware ID, using `SWDeviceLifetimeHandle` for removal, without importing a root certificate or enabling test mode?

The 24.12.24 source uses shared settings/named pipe and an adapter-wide swapchain processor. We currently reject a second MttVDD instance and require one configured monitor. Please clarify whether simultaneous instances are supported and whether a public per-monitor lifecycle API exists in a maintained release.

## 本项目待办 Issue：接线副屏 helper 与端到端验收

- 在真实云端设备完成本 workflow；保留首次编译/签名失败完整日志，逐项修复真实失败。
- 明确上述许可/二进制源码对应性和 Windows 签名支持后，另行批准正式驱动打包。
- 引擎持有 helper lease，完成管理员启动入口、按实际身份标记虚拟屏、HostOptions选择、先停 Sunshine 后撤销虚拟屏、崩溃恢复。
- 手机实际呈现新增屏 nonce、触摸/键盘改变新增屏窗口且主屏不接收，并按媒体合同验证断线/重连/停止。
