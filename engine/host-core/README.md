# MoFo 宿主核心（Sunshine 二改）

本目录保存用于构建内置被控端核心的补丁与说明，二进制不提交到仓库。

- 构建入口：`scripts/build-host-core.sh`
- CI：`.github/workflows/exe-desktop.yml` 的 `host-core` job
- 产物：`out/host-core/mofo-host-core.exe` + `assets/` + MinGW 运行库 + GPLv3 文件
- 许可：Sunshine 二改部分保持 GPL-3.0-or-later，MoFo 自有代码 AGPL-3.0-or-later
