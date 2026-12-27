# Windows 安装器

安装包采用 WiX 5.0.2 Burn、自包含 .NET 8 WPF 和内部 Windows Installer MSI。发布时输出 `Chenova-Oreach-v<版本>-windows-x64-setup.exe`，原有便携 ZIP 同时保留。

## 构建

在仓库主检出中安装 .NET 8 SDK 后，运行：

```powershell
python scripts/release_media/beta_package.py windows <基础便携包.zip>
python scripts/release_media/beta_package.py installer
```

第一步装配 `build/beta-image/ChenovaOreachControl`；第二步递归收割完整目录、发布自包含 WPF、构建两个安装范围的 MSI，再合并为单文件 Burn EXE。文件清单和 WPF 运行时依赖在构建时自动生成。版本、载荷字节数和各构建产物大小记录在 `build/windows-installer/build-report.json`。构建日志在该目录的 `logs/` 下。

升级说明在构建时解析并嵌入 WPF 资源，安装器离线运行也会显示相同内容。来源顺序为 `OREACH_RELEASE_NOTES_FILE`、`OREACH_RELEASE_NOTES`、`CHANGELOG.md` 当前版本章节；缺少精确版本时选首个有功能更新的 `[Unreleased]`，再选最新已发布章节，最后才读取 `release-notes.json`。发布工作流的 `release_notes` 输入会传入 Windows 打包步骤。

小型载荷构建验证不启动安装器、不调用 Windows Installer 安装：

```powershell
python scripts/release_media/windows_installer.py --smoke --output build/installer-smoke
```

这里的载荷只用于验证 MSI/Burn 编译链，不能作为客户端安装包发布。

## 工程结构

- `Core/`：界面与 Burn 共用的状态、安装参数、版本和路径规划。
- `UI/`：纯原生 XAML 窗口、离线 Resource 图片、交互和离屏截图。
- `Runtime/`：WiX 进程外 BA 入口、真实 Burn 检测/计划/执行回调、MSI 日志及注册表读取。
- `Package/`：标准 MSI，固定 UpgradeCode，`MajorUpgrade` 在 `InstallInitialize` 后移除旧版以支持事务回滚。
- `Bundle/`：Burn 自注册卸载/修改入口，按安装范围选择内部 MSI。
- `parity/`：只用于临时手动截图工作流的原型快照与比较脚本。

机器级 MSI 使用 `ALLUSERS=1` 和 Program Files；用户级 MSI 清空 `ALLUSERS`，使用 LocalAppData。双包使用户级安装无需为机器级组件申请提权；Burn 按选择执行其中一个包。混合范围链的 Burn 自身注册在启动安装的用户账号下，机器级应用载荷仍对所有用户可用。升级和维护沿用原有目录与安装范围。

用户数据位于 `%LOCALAPPDATA%\Chenova\Oreach-Control`，不进入应用文件清单，覆盖升级和修复保留数据。卸载时默认保留数据，关闭保留选项会在 MSI 卸载事务中删除启动安装器的用户数据目录。不会遍历其他用户的个人目录。

自启使用与客户端相同的 `HKCU\Software\Microsoft\Windows\CurrentVersion\Run\ChenovaOreachControl` 注册项，在当前用户登录后启动客户端。更新、修复和卸载确认执行计划后，安装器按安装目录识别客户端和随包辅助进程。客户端收到退出事件后执行托盘退出流程。安装器等待最多 15 秒，超时后结束残留进程，权限不足时请求 Windows 授权。

同一安装包重新运行进入维护页。每次构建为两种安装范围分配新的 MSI ProductCode，通过固定 UpgradeCode 支持同版本覆盖更新和旧版升级，禁止降级。安装器核对目标 MSI 的计划、执行结果及安装登记，跳过目标操作时显示失败。取消交给 Burn/MSI 并等待回滚完成。需要重启时提示用户手动重启。

版本使用 `major.minor.(patch*1000 + 阶段区间 + 序号)`：alpha 为 0–199、beta 为 200–399、rc 为 400–599、正式版为 999。例如 `0.5-beta.4 → 0.5.204`，`1.8.2 → 1.8.2999`。这让 Windows Installer 的三段比较保持预发布到正式版的顺序。

## 验证与截图

```powershell
dotnet build installer/windows/UI/Installer.UI.csproj -c Release
dotnet run --project installer/windows/Tests/Installer.Tests.csproj -c Release
python -m unittest discover -s installer/windows/Tests -p test_packaging.py
```

本机验证只构建和运行无窗口测试，不执行 `.msi`、Setup EXE 或客户端。

在「02 · 构建客户端与安装器」选择“安装器截图”或“全部”，或将安装器界面改动推送到 `dev`，即可在 `windows-2022` 生成对比图。它通过 `windows_installer.py --ui-only` 发布 UI，再由 `Chenova.Installer.exe --export-screenshots <目录>` 使用 `RenderTargetBitmap` 离屏导出固定 1080×700 场景；HTML 由固定版本 Playwright 无头 Chromium 离线渲染，并注入同一份构建时 Release Notes。Artifact 包含 WPF、HTML、并排图及 manifest，供人工检查。

生产 UI 隐藏模式预览 Tab，状态由 Burn 检测决定。截图模式只使用演示控制器，不能安装、卸载或启动应用。原型源文件是用户指定的 `MoFo-Remote(3)/installer-prototype/msi-installer.html`，快照仅替换离线图片引用。HTML 原型没有错误页，对比 manifest 会明确记录该场景跳过。

发布工作流保留便携 ZIP，安装器构建失败仍会上传已生成的 `dist/*`。截图工作流与发布之间没有依赖。
