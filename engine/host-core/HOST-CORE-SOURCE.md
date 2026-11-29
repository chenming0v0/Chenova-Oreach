# MoFo 宿主核心源码说明（GPLv3 合规）

本目录的补丁用于把上游 Sunshine 构建成无托盘、仅本机 API 的 MoFo 宿主核心。

- 上游：https://github.com/LizardByte/Sunshine
- 固定版本：`v2026.914.233613`
- 补丁：`patches/0001-headless-defaults.patch`、`patches/0002-skip-web-ui.patch`
- 构建脚本：`scripts/build-host-core.sh`（MSYS2 UCRT64 / Ninja / CMake）
- 构建参数：`-DSUNSHINE_ENABLE_TRAY=OFF -DSUNSHINE_BUILD_WEB_UI=OFF -DSUNSHINE_PUBLISHER_NAME=MoFo`

对应源码获取方式：克隆上述上游仓库并检出 `v2026.914.233613`，依序应用本目录全部补丁，再执行构建脚本，即可得到与本项目分发的 `mofo-host-core.exe` 对应的源码。

分发包内保留 `LICENSE-Sunshine.txt`、`NOTICE-Sunshine.txt` 与 `HOST-CORE-BUILD.txt`（记录实际 commit 与补丁列表）。
