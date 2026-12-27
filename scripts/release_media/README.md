# 客户端云端构建

在 [02 · 构建客户端与安装器](https://github.com/chenming0v0/Chenova-Oreach/actions/workflows/android-diagnostics.yml) 选择分支和目标。构建由 GitHub 托管的 Linux 与 Windows 运行器完成，版本取自 `gradle.properties` 的 `oreach.versionName`。日常测试和打包独立运行。

| 目标 | 可下载内容 |
| --- | --- |
| 发行包 | Android 和 Windows 两个平台的发行文件 |
| Android | ARM64 签名 APK 和当前提交的源码 ZIP |
| Windows | x64 便携 ZIP、单文件安装器 EXE、源码 ZIP。托盘菜单截图单独上传 |
| 截图包 | 供本机 Docker 模拟器采集界面的 x86_64 调试 APK |
| 安装器截图 | WPF 界面、HTML 原型、并排对比图及清单 |
| 全部 | 发行包、截图包和安装器截图 |

推送 `v*` 标签会构建发行包。推送 `dev` 上的安装器界面改动会生成安装器对比图。可在手动运行时填写 Windows 升级说明，留空时使用更新日志。

```sh
gh workflow run android-diagnostics.yml -R chenming0v0/Chenova-Oreach --ref dev -f target=全部
gh run list -R chenming0v0/Chenova-Oreach -w android-diagnostics.yml -b dev -L 5
```

在运行页底部的 Artifacts 选择对应平台，或将下面的 `RUN_ID` 替换为运行编号。

```sh
gh run download RUN_ID -R chenming0v0/Chenova-Oreach -p 'oreach-windows-*-x64' -D packages
gh run download RUN_ID -R chenming0v0/Chenova-Oreach -p 'oreach-android-*-arm64' -D packages
```

## 源码和运行时

`beta_package.py sources` 从总仓公开发布的 `v0.2.0-control2.1-beta.3.10` 获取固定媒体源码。`beta_native.py` 按当前检出的代码编译原生库。Windows 复用 `v0.2.0-control2.1-beta.3.14` 的便携运行时，桌面应用、引擎、隧道和安装器按当前提交构建。签名 APK 使用仓库配置的 Android 签名凭据。

原生媒体双机联调、跨端互通与历史归档回归保留为专项任务。日常打包直接从上述入口取源码，无需提供候选包或前置运行编号。
