# 客户端云端构建

在 [02 · 构建客户端与安装器](https://github.com/chenming0v0/Chenova-Oreach/actions/workflows/build.yml) 选择分支和目标。构建由 GitHub 托管的 Linux 与 Windows 运行器完成，版本取自 `gradle.properties` 的 `oreach.versionName`。日常测试和打包独立运行。

| 目标 | 可下载内容 |
| --- | --- |
| 发行包 | Android 和 Windows 两个平台的发行文件 |
| Android | ARM64 签名 APK 和当前提交的源码 ZIP |
| Windows | x64 便携 ZIP、单文件安装器 EXE、源码 ZIP |
| 截图包 | 供本机 Docker 模拟器采集界面的 x86_64 调试 APK |
| 全部 | 发行包和截图包 |

推送 `v*` 标签会构建发行包。客户端先上传便携包和源码，独立的安装器作业下载同一轮便携包，调用固定版本的[安装项目](https://github.com/chenming0v0/Chenova-Installer) 并单独上传 EXE。可在手动运行时填写 Windows 升级说明，留空时使用更新日志。

```sh
gh workflow run build.yml -R chenming0v0/Chenova-Oreach --ref dev -f target=全部
gh run list -R chenming0v0/Chenova-Oreach -w build.yml -b dev -L 5
```

在运行页底部的 Artifacts 选择对应平台，或将下面的 `RUN_ID` 替换为运行编号。

```sh
gh run download RUN_ID -R chenming0v0/Chenova-Oreach -p 'oreach-windows-*-x64' -p 'oreach-installer-*-x64' -D packages
gh run download RUN_ID -R chenming0v0/Chenova-Oreach -p 'oreach-android-*-arm64' -D packages
```

只改安装器或需要 WPF 界面对照图时，直接在[安装项目的构建页](https://github.com/chenming0v0/Chenova-Installer/actions/workflows/build.yml) 选择已发布版本和目标。客户端发版前在 `windows-control.yml` 更新安装项目的提交引用。

## 源码和运行时

`beta_package.py sources` 从总仓公开发布的 `v0.2.0-control2.1-beta.3.10` 获取固定媒体源码。原生媒体按平台、ABI 和输入文件最近一次变更的提交分开缓存。未命中时由 `beta_native.py` 重编，升级工具链或替换固定依赖时需同步更新缓存版本。Windows 复用 `v0.2.0-control2.1-beta.3.14` 的便携运行时，桌面应用、引擎、隧道和安装器分别使用当前客户端代码和固定版本的安装项目构建。签名 APK 使用仓库配置的 Android 签名凭据。

原生媒体双机联调、跨端互通与历史归档回归保留为专项任务。日常打包直接从上述入口取源码，无需提供候选包或前置运行编号。
