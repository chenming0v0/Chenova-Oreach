# MttVDD 用户模式签名与实际安装策略

核实日期：2026-11-29。适用对象仅为 `source-manifest.json` 固定的 24.12.24 amd64 包。

## 结论

该包的第三方驱动是 `MttVDD.dll`，导出 `FxDriverEntryUm`，INF 声明 UMDF2.25 与 IddCx；包中没有第三方 `.sys`。微软将 IDD 明确定义为 UMDF 用户模式驱动。INF 使用 Windows 自带的 WUDFRd 和 IndirectKmd，不随包提供或替换它们。因此，把该 CAT 的 `signtool verify /kp` 结果作为 MttVDD 用户模式包必过门槛属于策略误用。

普通 x64 Windows 的 PnP 包签名可以采用 WHQL 或合格第三方发行证书。此次保留固定 SignPath 包，改用明确的 `/pa` 验证 CAT 签名与 INF/DLL 成员，同时保留原 `/kp` 返回码和日志。签名通过只允许继续实际安装测试。更严格的系统版本、App Control、S mode 或生产认证要求仍由目标 Windows 决定；不得据此宣布所有 Windows 均可安装。

## 官方依据

- [Indirect display driver model overview](https://learn.microsoft.com/en-us/windows-hardware/drivers/display/indirect-display-driver-model-overview)：IDD 是第三方 UMDF 驱动，运行于 Session 0；模型为用户模式。
- [PnP device installation signing requirements](https://learn.microsoft.com/en-us/windows-hardware/drivers/install/pnp-device-installation-signing-requirements--windows-vista-and-later-)：驱动包 CAT 可由 WHQL 或第三方发行证书签名；内核加载还有单独要求。S mode、非 x86/amd64 等平台存在更严格的 WHQL 要求，适用测试类别存在时应获取 WHQL。
- [SignTool](https://learn.microsoft.com/en-us/windows-hardware/drivers/devtest/signtool)：`/pa` 检验 PnP 安装签名；`/kp` 增加内核模式签名策略。官方给出的 CAT PnP 验证示例使用 `/pa`。
- [Driver signing policy](https://learn.microsoft.com/en-us/windows-hardware/drivers/install/kernel-mode-code-signing-policy--windows-vista-and-later-)：Windows 10 1607 起新内核驱动的 Dev Portal 签名要求。生产签名路线为 HLK/HCK 测试与 Hardware Dashboard 提交；Windows 客户端测试用 attestation 不能代替完整生产认证。
- [GitHub-hosted runners reference](https://docs.github.com/en/actions/reference/runners/github-hosted-runners)：托管 Windows VM 以管理员运行。任务81记录的 run46258739678 已有 session2、interactive=true、DISPLAY1 1024×768；每个新 run 仍须检查自己的实际桌面。

上述判断结合官方文档与本包实际 INF/PE/成员组成，不来自第三方问答。Microsoft 文档原始 Markdown 留在 `父仓.local/control2-ci/vdd-audit-task84/microsoft-docs-20261129.zip`。

## 已有真实证据

[run46266005059](https://github.com/chenming0v0/Chenova-Oreach/actions/runs/46266005059) 与 [run46265999771](https://github.com/chenming0v0/Chenova-Oreach/actions/runs/46265999771) 均基于 `043db6621cfe5d38fea6041546b9a8c761852c50`。前者原始产物证明 DLL/CAT Authenticode 为 Valid、证书指纹符合锁、INF/DLL 的 `/pa /c` 成员检查成功；`/kp` 失败原因为证书链不通向 Microsoft Root。构建此前因 GUID 声明与 CMake 路径转义失败，device job 未运行。

原始完整 job 日志、run 元数据、driver 产物的逐字节文件 ZIP 均在 `父仓.local/control2-ci/vdd-audit-task84/`。新脚本尚未云端运行，不能把旧包签名成功当作新构建或安装成功。

## 云端放行顺序

1. GitHub 内置 `RUNNER_ENVIRONMENT=github-hosted`、Windows/X64、真实管理员及交互桌面；从 helper 的实际 CCD 枚举确认显示器。
2. 记录 Windows edition/build、runner image、session、Secure Boot 查询结果、`bcdedit /enum {current}` 与 Device Guard 策略。拒绝已启用 testsigning/nointegritychecks。Secure Boot 是宿主镜像实际属性，本测试不改变它；结果必须附带其原始值，不将非 Secure Boot 环境结果冒充 Secure Boot 生产验收。
3. 在安装机复核原始 ZIP、所有成员 hash、UMDF PE 导出、DLL/CAT Windows Authenticode 和固定签名证书、InfVerif、CAT `/pa` 及 INF/DLL `/pa /c`。XML 仅为附带设置文件，固定 INF 的 CopyFiles 只安装 DLL；XML hash 仍必须匹配。
4. `pnputil /add-driver MttVDD.inf /install` 暂存原官方包，再由 helper 的 `SwDeviceCreate` 枚举并绑定。必须观察实际目标、绑定 OEM INF/DLL hash、独立扩展、DXGI 两屏 nonce、模式切换、EOF/崩溃恢复与本次 OEM 包清理。
5. acceptance 读取同 run/attempt/SHA 的安装、签名、云设备和设备用例 JSON，验证两张 BMP 的存在及 hash、原始 pnputil/setupapi 日志。缺失或失败都不放行。

`/kp` 在这里明确是非适用诊断；其余签名、安装和行为检查仍失败即停止。`production_installable=false` 保持不变：源码对应性/许可、生产 Windows 认证与手机媒体闭环未完成。

## 若目标系统拒绝

先按 `install-status.json.stage`、`pnputil-add.log`、`setupapi.dev.log`、Code Integrity/UMDF 事件定位实际阻断。不得导入根/发行者证书、自签、启用测试模式、关闭 Secure Boot 或完整性检查。

若目标 edition/策略要求微软签名，应由组件维护者以明确对应源码和许可的包完成目标平台 HLK/WHCP 与 Hardware Dashboard 签名，并发布对应版本及构建来源证明；本项目再固定新包 hash、复核来源和重复设备验收。若仅为当前 hosted Windows Server 的平台或图形能力限制，保留该 run 失败，另在真正云端的目标 Windows x64 桌面完成同样用例。没有这些实证前，不替换已固定来源，也不声称安装可用。
