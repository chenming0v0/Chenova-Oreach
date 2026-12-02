# 完整媒体候选与正式发布

本目录仅负责发布材料、最终包和证据的装配。媒体构建继续使用 `scripts/media` 的固定来源producer。正式应用后端继续使用既有OpenAPI合同；此处的JSON均为离线构建/验收账本。

## 云端调度

所有命令从Chenova-Oreach仓库执行。先由主集成方提交当前dev源码及审核后的两份expanded lock；本轮没有Git写入。每个run必须绑定同一完整source SHA，分支推进后旧SHA的producer、候选或证据都不能复用。main以同样步骤从main自己的SHA重新生成。

```bash
# 路径由主集成方填入已审核并提交的实际锁文件路径，不接受bootstrap快照发布。
gh workflow run media-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev \
  -f clients_expanded_lock="$CLIENTS_LOCK" -f sunshine_expanded_lock="$SUNSHINE_LOCK" \
  -f interactive=true

# 明确指定上一步run及attempt；不搜索最近成功包。
gh workflow run release-media-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev \
  -f mode=build -f producer_run="$PRODUCER_RUN" -f producer_attempt="$PRODUCER_ATTEMPT"

# 主集成方增加下文release-acceptance接缝并完成实际云端验收后，晋级同一批字节。
gh workflow run release-media-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev \
  -f mode=promote -f candidate_run="$CANDIDATE_RUN" -f candidate_attempt="$CANDIDATE_ATTEMPT" \
  -f evidence_run="$EVIDENCE_RUN" -f evidence_attempt="$EVIDENCE_ATTEMPT"
```

### 试用包（preview）

`mode=preview`给负责人自用试装，不是候选，也不改变正式门槛：

```bash
gh workflow run release-media-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev   -f mode=preview -f producer_run="$PRODUCER_RUN" -f producer_attempt="$PRODUCER_ATTEMPT"
```

- 与`build`走同一套编译、签名、平台测试和安装检查，只放开两点：Windows原生包可以是未审核的bootstrap锁快照；producer可以来自dev/main上的祖先SHA，前提是两者之间没有改动`producer.py`里`NATIVE_INPUTS`列出的原生构建输入，且上游锁相同。
- 所有账本的`status`为`preview`。产物为`oreach-preview-{windows,android}-SHA-RUN-ATTEMPT`，文件名带`preview-短SHA`，附`PREVIEW.json`（`promotable=false`、所用producer的SHA/run）。
- 不上传`media-*-candidate-assets-*`；`promote.py`找不到候选artifact，且只接受`status=candidate`，因此预览run无法晋级。

`windows-control2.yml`及`android-control2.yml`现为带必填producer run/attempt的手动/reusable工作流，由新入口一起调用；取消旧的独立push/PR发布触发，避免同次变更重复编译昂贵媒体库或在无producer时继续交付引擎壳。它们也可单独dispatch生成候选，但正式晋级只接受新统一入口的候选run。

构建模式只在各候选构建job成功后通过，保留候选artifact并明确完整媒体验收尚未完成；正式发布只能由promote模式校验证据后产生。producer总体可以因尚无交互资源而失败，但构建所需的确切jobs必须成功：Windows为`windows-native`和`sources-and-sunshine / {source-license,protocol-mtu,windows-sunshine}`；Android为`android-dependencies (ABI)`及`sources-and-sunshine / source-license`。候选不使用旧的`Chenova-Oreach-*-release-assets`名称，避免现有发布收集器误发布。只有promote成功才产生`Chenova-Oreach-complete-media-release-SHA-RUN-ATTEMPT`。

## 输入与最终布局

`producer.py`通过GitHub API核对仓库、工作流路径、dev/main、完整SHA、run/attempt、完成状态和实际job结果；通过确切artifact ID下载，并验证GitHub提供的SHA256摘要。消费当前producer已有名字与ZIP，无需修改media workflow的构建接口：

- `media-native-clients-RUN-ATTEMPT/media-release-clients-complete.zip`
- `media-windows-sunshine-RUN-ATTEMPT/media-release-windows-complete.zip`
- `media-ndk-ABI-RUN-ATTEMPT/media-release-ABI-complete.zip`

每包核对`BUILD-INFO`、来源锁、完整`SHA256SUMS`实体集合；Windows要求`dependency_lock_mode=locked`。对应源码ZIP逐条核对文件账本及hash、35项固定来源和许可，并再次核对MSYS2二进制/源码/签名/许可实体和expanded lock。使用`common.py`适配独立producer身份，没有通过改写`GITHUB_RUN_ID`欺骗旧同run校验器。

Windows `app/resources/native`包含当前构建引擎、两个客户端DLL、实际FFmpeg/SDL/Opus及其传递DLL、同次源码构建的tsnet。`app/resources/media/sunshine`包含真实Sunshine、assets/web、shaders、动态加载的zlib及受控host标记。`app/resources/oreach-platform.json`启用内嵌tsnet，官方origin读取可选仓库变量`OREACH_OFFICIAL_ORIGIN`。`media-compliance`随EXE和portable提供完整媒体源码ZIP、Rust/Go实际构建依赖对应源码、Oreach当前源码、SPDX、许可与生产run记录。JVM/JRE继续保留原许可流程。

Android复用当前NDK28.2/API24双ABI媒体包，设置`OREACH_ANDROID_HOST_LIB_DIR`后构建engine，生成该SO的正式UniFFI；应用原有CMake构建同Engine registry的JNI shim。tsnet通过固定Go1.27.1、只读模块图和NDK API24编译器新构建，最终API24设备实际加载是硬门禁。`android.init.gradle`仅注入本目录生成的assets和`tests/release_media/android`测试源，未修改androidApp源码/Gradle。APK的`assets/media-compliance`包含媒体、Rust、Go和Oreach对应源码及许可；分发目录另有可独立下载的源码归档。

Android保留现有四个CONTROL2签名secret引用，不读取仓库secret内容、不输出密钥；release仍为arm64正式签名/R8。最终APK必须含engine、host、protocol、sink、tsnet、registry、唯一libc++和JNA，校验ELF64架构/全部DT_NEEDED/SONAME/真实C/JNI导出/16KiB LOAD及ZIP对齐，装载段指纹与本次stage一致。API24和API37 16KiB继续执行平台smoke，并新增最终APK全部生产库实际加载；这不替代首帧/声音/输入验收。

Windows保留per-user安装。PE闭包按实际目录解析，不能借用runner安装的VC或MSYS运行库；安装前/中文路径便携重定位/安装后均核对媒体资产hash并云端实际加载C ABI。源码ZIP内可以有驱动源码，运行镜像拒绝SYS/INF/CAT和驱动安装器。虚拟显示器77当前签名与设备验收待完成，不能随包自签或隐式提权安装。

## 主集成方需要接入的真实验收

本轮不修改`media-control2.yml`、应用或引擎。主集成方在media工作流增加可选`candidate_run`、`candidate_attempt`输入和名称为`release-acceptance`的job。该job从**相同SHA**的统一候选run下载确切APK/EXE/portable，验证候选账本，运行74/75/79及77实际生产入口/云端设备矩阵；成功后上传：

`release-media-acceptance-RUN-ATTEMPT`，目录内为`acceptance.json`、真实原始证据文件、完整`SHA256SUMS`。使用`common.seal(root)`封存。失败时仍可上传失败证据，promote会拒绝非passed状态。验收job成功不能通过固定字段代替真实harness结果。

`acceptance.json`的精确数据形状由`acceptance.py`校验：

- 顶层`schema=1,status=passed`以及`repository/source_sha/run_id/run_attempt/lock_sha256`绑定**验收run**。
- `candidate`为候选run的同样五个身份字段，加`assets`映射。映射必须准确等于两个`release-candidate.json`里的APK/EXE/portable hash，加`oreach-windows-dist.zip`及`oreach-android-dist.zip`的hash。完整分发归档受绑定，不能只验APK后替换源码包。
- `cases`必须完整包含`windows-windows,windows-android,android-windows,android-android,android-api24,android-api37-16k,android-arm64-release-r8,cancel-restart-cleanup,tailnet-media-consent,virtual-display-signed-device`。
- 每项`status=passed`及非空`evidence`相对路径→SHA256映射，路径必须指向真实非空原始证据文件。四方向要求`entry=production-shared-route`、`duration_seconds>=30`、真实`frames_presented/audio_captured_frames/audio_played_frames>0`、`os_input_feedback=true,closed_and_released=true`。Android输入闭环选API24–33确实可控制的host；API34+仅观看另保留原生能力事实。
- API项分别要求`api=24,page_size=4096`及`api=37,page_size=16384`，均`native_load=true`。arm64项要求`abi=arm64-v8a,variant=release,r8=true`。
- 虚拟显示器要求`signature=trusted-production,device_tested=true,admin_entry=separate-explicit-elevation`。77必须先完成真实受信任签名和设备验收，再提供独立显式管理员入口；本轮没有把驱动装入per-user包。

`promote.py`还核对候选Windows job、两个Android构建job、API24/37 smoke jobs均成功；验收run的`release-acceptance`成功。候选与验收都不以整场run的绿色代替逐job/逐证据校验。生产交互可能依赖单独注册的云端设备，不能用当前电脑补验。

## 本机允许的文件检查

```bash
export RELEASE_FIXTURE_ROOT="$SCRATCH/release-fixtures"
python -B tests/release_media/test_packaging.py
python -B tests/release_media/test_android_archive.py
```

仅临时文件/ZIP/hash/ELF结构夹具，禁止把结果解释为编译、DSO加载或媒体运行通过。`windows_load.py`、`tsnet.py`、`android-release-smoke.py`含云端运行保护。构建脚本及应用本机均未执行。
