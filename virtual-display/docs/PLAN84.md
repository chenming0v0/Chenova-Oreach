# 任务84实施方案（修改前）

1. 保留主代理未提交的 `helper/common.cpp` `<objbase.h>` 和 driver CMake 的四个输入 `file(TO_CMAKE_PATH)` 修复。已读 task84、CLOUD-ONLY、report77、全部既有 docs、独立 helper/测试/CI 源码，核对真实 run46266005059 的声明错误、路径转义与 `/kp` 失败。当前分支 dev2，范围内 diff --check 通过，自有文本为 LF。
2. 逐项核对 Windows API 的声明与库、固定上游工程和 NuGet 输入，只修确定问题。保留完整上游源码与许可字节，不以本机编译验证。编译及设备操作只允许真正 GitHub 托管 Windows。
3. 根据 Microsoft 官方 IDD、PnP、SignTool 文档区分用户模式包与内核签名。固定包无第三方 SYS；Windows 内置 WUDFRd/IndirectKmd 的存在不能把 MttVDD.dll 变成内核驱动。采用明确的 `/pa` CAT 签名与安装成员验证；保留 `/kp` 原始失败作为诊断，并把适用性写入 JSON。签名通过仅允许继续尝试真实系统安装，生产发布门槛仍关闭。
4. 将专用设备 job 改为 GitHub-hosted windows-2022，取消不存在的 self-hosted 标签/人工环境变量/证明文件依赖。直接记录 Actions 内置环境、Windows 版本、管理员、会话、原始启动与安全策略和 helper 实际桌面。保留 Secure Boot 要求，策略拒绝立即留证失败，不降低安全设置。
5. 验收必须串联原包复核、pnputil 暂存、SwDevice 绑定、独立扩展、双屏 DXGI nonce、模式切换、EOF与崩溃恢复、只清理本次 OEM INF。增加必要的失败诊断，acceptance 必须读取实际证据而非仅以 job 状态宣称成功。
6. 运行本机允许的 AST/YAML/PowerShell 语法、归档/hash、diff/LF 静态验证；保存真实历史云端日志及官方文档证据。禁止 Git 写入和代理通信，因此不发布或 dispatch 未提交修复；report84 精确列出后续云端命令与待验项目。

实施核验后的调整：固定 SDK x64 NuGet 实际库目录为 `c/um/x64` 和 `c/ucrt/x64`，据此修正 CMake；Swdevice.lib、Ole32.lib 与 WDF stub 导出均经归档字节确认，不额外改链接库。托管镜像 Secure Boot 改为记录原始状态，仍拒绝 testsigning/nointegritychecks，任何安全设置不改动；结果只描述该具体系统环境，生产门槛保持关闭。
