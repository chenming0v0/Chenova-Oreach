# 任务77实施方案

1. 来源：固定 VirtualDrivers/Virtual-Display-Driver 24.12.24 / b07c8cc80c95042a8b5a1a97e67c8e4a51ab8c10。完整原始源码 ZIP 随目录保存，逐文件 SHA-256 另列。官方 driver-only 包只作验证性集成；源码重建物始终标记 unsigned，不冒充官方签名包。
2. 许可：官方根许可为 MIT，保留版权全文；Driver.cpp 仍有 Microsoft 样例版权，记录 MS-PL 来源与上游澄清 Issue 草稿。在源码对应性、许可与 Windows 签名策略核验完成前，不放行正式驱动再分发。
3. 独立 C++17 helper：不链接应用 workspace。使用 SwDeviceCreate/SwDeviceClose 和 INF 已声明的 MttVDD 硬件 ID，持有本会话软件设备句柄；查询实际 CCD/SetupAPI 关联，拒绝已有同款设备，避免全局配置与命名管道冲突。
4. 显示事务：变更前持久化原始活动拓扑与可用目标身份。仅增加自己设备的路径；SetDisplayConfig 临时应用，不写数据库、不切换主屏；枚举实际支持的宽高/整数刷新率，验证扩展屏独立位置及既有显示不变。停止/EOF移除自己设备、恢复原拓扑；崩溃由系统关闭句柄拔除设备，下次 recover 用持久记录完成恢复。外部热插拔/设置变化导致身份不一致时保留恢复记录并明确冲突。
5. 接口：UTF-8 JSONL 响应，实际 GDI display_id、monitor_device_path、adapter LUID、target_id、几何、恢复 token。常驻 lease 经 stdin 接收 status/modes/resize/stop；上层关闭 stdin 等待退出。所有权与恢复记录留在本机可信调用方，不接受远端任意路径。
6. 云端入口：专用 workflow 构建 helper 与原始驱动、校验原始包 hash/PE/INF/CAT/签名，归档完整来源/许可/日志。安装、真实扩展、像素、移除恢复只在经标记的云端 Windows 管理员交互设备；缺环境或签名失败明确失败，禁止测试签名和信任根导入。
7. 范围内交付接口接线说明、Issue文本和 report77。现有 host 使用实际 GDI display_id；其 virtual_display 名称猜测需要由 owner 换成 helper 的目标身份。手机端媒体、触摸闭环由后续装配验收。

本轮源码前置核对：任务77及其四份必读资料、媒体合同全文、Windows host 显示/配置、FFI Windows装配、报告36全文、DECISIONS、旧37-09/00已读。git diff --check 原有变更通过。新自有文本为 LF；上游 UTF-16/CRLF 文件保留在原始 ZIP 内，不做行尾重写。云端 dispatch 需要新 workflow 先被 owner 提交；本任务禁止 Git 写入，因此只交付未运行入口，不能编造 run URL。
