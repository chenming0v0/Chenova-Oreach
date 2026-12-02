# 完整媒体候选与正式发布

本目录负责候选包、对应源码和正式晋级材料。原生构建继续使用 `scripts/media` 的固定上游来源。

## 云端调度

只改应用层时，直接在 `dev` 调度候选构建。该入口为两平台选择同一个已成功产出全部所需原生包的 `dev` 运行，不要求其源码 SHA 等于应用 checkout。修改了原生代码、构建输入或 ABI 时，先运行新的原生构建，再用 `producer_run` 和可选 `producer_attempt` 指定这组产物。

```bash
# 原生代码变更或需要新审核锁的原生包时，填写已提交的锁路径。
gh workflow run media-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev \
  -f clients_expanded_lock="$CLIENTS_LOCK" -f sunshine_expanded_lock="$SUNSHINE_LOCK" \
  -f interactive=true

# 不指定 run 时，复用 dev 最近齐备的一组原生包。
gh workflow run release-media-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev \
  -f mode=build

# 主集成方增加下文release-acceptance接缝并完成实际云端验收后，晋级同一批字节。
gh workflow run release-media-control2.yml --repo chenming0v0/Chenova-Oreach --ref dev \
  -f mode=promote -f candidate_run="$CANDIDATE_RUN" -f candidate_attempt="$CANDIDATE_ATTEMPT" \
  -f evidence_run="$EVIDENCE_RUN" -f evidence_attempt="$EVIDENCE_ATTEMPT"
```

`windows-control2.yml` 和 `android-control2.yml` 也可独立 dispatch，默认复用本平台所需的最近成功产物。正式晋级仍只接受统一入口生成并实际验收过的候选。`dev` 的 Windows 候选允许用 bootstrap 包，此时标记为 `preview`，不具备晋级资格。正式 Windows 候选须选用已审核锁生成的客户端和 Sunshine 包。

候选构建由实际 job 的结果判定；正式发布只能由 `promote` 在实际验收后生成。生产者整轮可以因后置交互用例失败，但 `source-license`、所需 Windows/NDK 原生 jobs 必须成功，且产物尚未过期。只有 promote 成功才生成 `Chenova-Oreach-complete-media-release-SHA-RUN-ATTEMPT`。

## 输入与最终布局

`producer.py` 从本仓 Media Native Control2 的原生构建 jobs 选择实际完成的包，按 artifact ID 下载并解包。既有产物布局不变：

- `media-native-clients-RUN-ATTEMPT/media-release-clients-complete.zip`
- `media-windows-sunshine-RUN-ATTEMPT/media-release-windows-complete.zip`
- `media-ndk-ABI-RUN-ATTEMPT/media-release-ABI-complete.zip`

每个原生包的对应源码 ZIP、许可、SPDX 和原始锁与运行库一起交付，不用当前应用 checkout 的锁替代。Rust/Go 收集发现单个依赖无许可文件时记录告警并继续；已有许可和 Cargo 声明照常收集。外部固定源码、工具链和 MSYS2 的取包验签继续由构建流程执行。

Windows `app/resources/native`包含当前构建引擎、两个客户端DLL、实际FFmpeg/SDL/Opus及其传递DLL、同次源码构建的tsnet。`app/resources/media/sunshine`包含真实Sunshine、assets/web、shaders、动态加载的zlib及受控host标记。`app/resources/oreach-platform.json`启用内嵌tsnet，官方origin读取可选仓库变量`OREACH_OFFICIAL_ORIGIN`。`media-compliance`随EXE和portable提供完整媒体源码ZIP、Rust/Go实际构建依赖对应源码、Oreach当前源码、SPDX、许可与生产run记录。JVM/JRE继续保留原许可流程。

Android复用当前NDK28.2/API24双ABI媒体包，设置`OREACH_ANDROID_HOST_LIB_DIR`后构建engine，生成该SO的正式UniFFI；应用原有CMake构建同Engine registry的JNI shim。tsnet通过固定Go1.27.1、只读模块图和NDK API24编译器新构建，最终API24设备实际加载是硬门禁。`android.init.gradle`仅注入本目录生成的assets和`tests/release_media/android`测试源，未修改androidApp源码/Gradle。APK的`assets/media-compliance`包含媒体、Rust、Go和Oreach对应源码及许可；分发目录另有可独立下载的源码归档。

Android release 仍走 arm64 签名/R8。最终 APK 检查实际库、ELF 架构、动态依赖、SONAME、C/JNI 导出、16 KiB LOAD 和 ZIP 对齐。API 24/37 的 x86_64 debug APK 继续在模拟器上真实安装并加载生产库。

Windows 保留每用户安装。按真实目录检查 PE 依赖，在原镜像、中文路径的便携包和安装后的镜像中实际加载 C ABI。源码 ZIP 可含驱动源码，运行镜像禁止混装驱动和驱动安装器。候选分发 ZIP 只做一次打包；正式候选保留原晋级使用的清单。

## 主集成方需要接入的真实验收

主集成方需在媒体工作流接入 `release-acceptance` job。正式晋级规则不变：该 job 从相同应用 SHA 的统一候选 run 下载确切 APK/EXE/portable，验证候选账本，运行实际生产入口和云端设备矩阵；成功后上传：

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
