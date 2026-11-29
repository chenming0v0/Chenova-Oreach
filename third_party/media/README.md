# 固定媒体来源与云端构建

任务 46 交付独立的源码/许可流程，以及随 Oreach 分发的 Windows Sunshine 内部子进程构建入口。

`upstreams.lock.json` 固定 33 个来源，包含 Sunshine `738edb646494753fed1a4e4155389ae8e6e11fba`、客户端 common-c `b618ef257573b49d779ed8bf47ff1f46deca7154`、Sunshine 自用 common-c `b4ee1cea3d19e13c0b37c26585e6b1ee174effcb`、build-deps 与实际 gitlinks。构建不解析浮动分支/tag。未消费的文档、测试及其他平台 gitlink 带排除理由；OpenSSL 的 `.gitmodules` 由上游 export-ignore 排除，锁中仍保留固定树的全部 gitlink。

AMF 只使用 build-deps `cmake/ffmpeg/amf.cmake` 指定的 57 个 SDK 头和 LICENSE/README，锁按固定 commit 列出 59 个文件的 Git blob SHA-1、下载 SHA-256 与规范 JSON 清单 SHA-256。历史第三方二进制不进入源码包。

源码准备及静态检查可在本机执行；所有 CMake、原生编译和 Windows 依赖准备只在 GitHub Actions 执行。

```bash
python -B tests/media/build/test_foundation.py
python -B scripts/media/fetch_sources.py --lock third_party/media/upstreams.lock.json --output build/media-sources --verify --locked
python -B scripts/media/package_sources.py --lock third_party/media/upstreams.lock.json --sources build/media-sources --output build/media-release-source --zstd
```

Python 3.12+；`--zstd` 额外需要 `zstd` CLI，省略时生成 ZIP。输出目录必须是新的；已有来源目录只允许完整文件账本验证通过后复用。临时下载及解包失败不会发布成功目录。缓存 hash 错误立即失败，不以新网络内容静默替换。安全解包检查路径穿越、Windows ADS/设备名、大小写碰撞、硬链接/软链接、特殊文件、目录循环；内部链接展开为普通实体，Windows 无需链接权限。所有归档用目录遍历保留隐藏文件。

补丁由锁内 `patch_series` 固定路径与 SHA-256，按顺序严格应用文本 unified diff，context 不符或重复应用失败。角色 owner 的 moonlight/Android 补丁完成后须在锁里显式登记；不自动扫描并执行未知补丁。当前本任务补丁均位于 `scripts/media/patches/`。

云端入口：

```bash
gh workflow run media-source-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev2 -f windows=true
gh run list --repo chenming0v0/Chenova-Oreach --workflow media-source-control2.yml --limit 5
gh run download RUN_ID --repo chenming0v0/Chenova-Oreach --dir artifacts/media-RUN_ID
```

工作流可先用 `-f windows=false` 仅验证来源/许可。源码 job 通过后 Windows job 独立运行；不依赖其他媒体模块的合入。Windows runner 为 `windows-2022`，MSYS2 为 `UCRT64`，CMake/Ninja 依固定 Sunshine 官方 `ci-windows.yml`，关闭 docs/tests/tray 与 Qt，使用官方 Windows Node 24 构建 Web UI。内部子进程便携包不需要 WiX，固定补丁提前返回 WiX 配置文件。仅这些功能裁剪会改变上游配置。

```bash
# 以下只能在 GitHub Actions 的 UCRT64 shell 中执行。
python -B scripts/media/build.py --target windows-x64 --profile release
# 审核并提交首轮 windows-expanded-lock.json 后，在仓库内指定该锁：
python -B scripts/media/build.py --target windows-x64 --profile release --expanded-lock scripts/media/windows-expanded-lock.json
```

首轮实际 MSYS2 版本、二进制包/对应完整源码包 SHA-256、签名验证、许可正文形成 expanded lock，状态为 `bootstrap-review-required`。后续 `--expanded-lock` 下载固定包、安装并核对整个 UCRT64 包集合；工作流 `expanded_lock` 输入接受该仓库相对路径。新增/缺失包或版本不同立即失败。包源码只允许来自官方对应 `.src.tar.zst`，缺实体/许可证则失败。npm 按上游 package-lock 的 SHA512 SRI 下载全部依赖，缓存后 `npm ci --offline --ignore-scripts`；构建时不隐式更新依赖。固定 FFmpeg asset 下载后用 SHA-256 验证，并与完整 build-deps 源码/补丁一起交付。

libvirtualhid 的 driver、broker 和实际 SPDX 标记 SAL 的源码从分发树删除；MIT 后端补丁停用 broker 连接，保留 SendInput 键鼠/系统触笔触摸功能，许可管理使用上游明确返回不可用的实现。驱动键鼠描述符头不编译。CMakeCache、compile_commands 和实际 Ninja 头文件依赖均需审计。不能因为三个 BUILD 选项为 OFF 就判断 SAL 已完全排除。

主要产物：

- `media-sources.tar.zst` 或 `media-sources.zip`：完整消费来源、gitlink 树、补丁、构建脚本、许可、文件 hash、SPDX 与 BUILD-INFO。
- `sunshine-windows-x64-portable.zip`：真实 sunshine.exe、assets/Web UI/shaders、上游安装资源、递归 PE 运行依赖及许可证。
- `media-release-windows-complete.zip`：外层归档，含便携包、对应源码、完整 MSYS2/npm/FFmpeg 来源、BUILD-INFO、expanded lock、CMake/编译/链接证据及 SHA256SUMS。

BUILD-INFO 写完整 Oreach SHA、上游 SHA、run_id/run_attempt、lock hash、工具链、真实状态。自有构建脚本为 AGPL-3.0-only，上游源码保留原许可，详见 `NOTICE.media.md`。源码 job 成功代表来源准备通过；Windows job 成功代表内部 Sunshine 构建/打包通过，完整应用和四方向媒体 E2E 状态仍为 pending/not-run。

`build.py --target android-arm64|android-x86_64` 和 `--component application` 检查当前平台 CMake 文件后以状态 2 返回待接线，不生成空库/空 APK。本任务不改根 Cargo、Gradle、原生 CMake 或现有工作流；这些模块由对应 owner 装配。

当前 npm 来源校验包含 292 个包。291 个包的许可正文已归档；`eastasianwidth@0.2.0` 仅为开发工具且上游该版本未附正文，CI 缓存可用，发行源码资产明确排除其 tarball 并保留 hash/来源记录。运行依赖缺少许可正文时仍失败。
