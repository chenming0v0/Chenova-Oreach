# GitHub-hosted Android 设备就绪门禁

入口：`scripts/media/android_device_readiness.py`。适用设备为当前双端验收的 Google APIs / API34 / x86_64 AVD，默认用户 0、Pixel Launcher、英文系统 ANR 文案。只在真正 GitHub-hosted Linux runner 上执行真实命令；本机允许纯函数及注入 mock 回归。

## CLI 与结果

```bash
# 仅在 GitHub-hosted Linux；output 必须是本次调用的新目录。
python3 -B scripts/media/android_device_readiness.py \
  --serial "$ANDROID_HOST_SERIAL" \
  --phase pre-case --label 'consentStopAndRotation/audio-false/host' \
  --timeout 90 --output "$RUNNER_TEMP/android-host-pair-evidence/readiness/example-host"
```

`--phase` 为 `boot` 或 `pre-case`；`--label` 记录角色和场景，两个阶段都执行完整健康检查。`--timeout` 是一次调用的唯一总预算，默认 180 秒、最大 360 秒，包含来源校验、连接、boot、UI 取证、最多一次恢复和稳定观察；所有命令最多使用剩余预算中的 15 秒，轮询间隔最多 2 秒。host/client 每次调用各自使用独立目录和预算。业务 instrumentation 的超时保持原值。

真实执行要求 `GITHUB_ACTIONS=true`、`RUNNER_ENVIRONMENT=github-hosted`、`RUNNER_OS=Linux`、实际 Python 平台为 Linux、`GITHUB_SERVER_URL=https://github.com`，并拒绝实际主机名或 COMPUTERNAME/RUNNER_NAME 包含 hei1491。CLI 没有跳过校验或 mock 开关。每次子进程调用重新校验环境；首次 ADB 前验证 HEAD 等于 `GITHUB_SHA` 且 helper 文件已提交并与 HEAD 一致。

退出码：0 表示 `status=ready`；1 表示已采集诊断的 `status=blocked`；2 表示云端边界、身份、参数或证据输出目录错误。就绪结果只作为设备前置条件，原有双端业务结果继续独立决定通过与失败。

## 判定与恢复

1. 等待明确的设备连接、`sys.boot_completed=1`、bootanim 停止；核对 serial、API、ABI、emulator 标志与 kernel boot ID。
2. 在任何导航前采集窗口、进程、错误 logcat、PNG 和 UI XML。UI dump 后再次读取窗口与错误日志，检查 dump 期间发生的故障。每次使用唯一远端 XML 路径，避免读取旧文件。
3. 同时核对 Android 包的精确 `Pixel Launcher isn't responding` 标题、`aerr_close/aerr_wait` 控件、`Application Not Responding: com.google.android.apps.nexuslauncher` 焦点、当前 launcher PID 与日志 ANR PID，才进入恢复候选。操作前再次完整采证并要求 PID 不变。
4. 恢复最多执行一次 `am force-stop --user 0 com.google.android.apps.nexuslauncher` 和显式 HOME 启动；随后重新验证 launcher 与整个交互流程。没有坐标点击、通用关窗、权限批准、清除 logcat 或重启设备的路径。恢复命令失败也在原预算内尝试留存后置诊断，保留原失败原因。
5. 完成显式 HOME → Settings → HOME 键返回桌面，检查相应窗口焦点、可交互 UI 节点，再间隔观察一次桌面；新 ANR、boot ID 变化或采证失败都阻断。

| `reason` | 处理 |
| --- | --- |
| `system_ui_ready` | 前置条件就绪，继续原测试 |
| `product_failure` | Oreach ANR/崩溃，保留产品失败 |
| `system_failure_requires_fresh_boot` | 系统服务 ANR/崩溃，本次设备不可继续；另起新的健康启动 |
| `unhandled_process_failure` / `unverified_dialog` / `unhandled_foreground_window` | 未确认故障或授权窗口，阻断且不执行导航/恢复 |
| `launcher_recovery_exhausted` | 一次定向恢复后仍不健康，阻断 |
| `new_launcher_anr_without_verified_dialog` | 检查期间新发生 ANR，但未满足精确恢复条件 |
| `total_budget_exhausted` / `tool_timeout` / `tool_failed:*` | 保留已取得的原始证据，阻断 |

没有当前弹窗的历史 launcher ANR 仍须完成全套交互与稳定观察；历史 Oreach、其他应用或系统服务故障保持阻断。helper 不清理故障记录来取得成功。

## 交接给 workflow / 编排 owner 的调用点

以下行号基于 Oreach `0d2521723432a8b215d7d31fcf81f1d227b0beda`。本提交仅提供 helper、回归和本说明；接线由持有 workflow/配对编排写集的 owner 完成。

### 启动阶段

`.github/workflows/media-control2.yml` 的 `android-host-pair` job，1061–1085 行当前同时启动两个 AVD，再分开等待设备和 boot flag。调整为以下顺序：

1. 保持现有 AVD 创建、KVM、image 和 emulator 参数，先 `adb start-server`。
2. 启动 host，立即记录 `host_pid` 和 PID 文件，在启动 client 之前调用：

```bash
python3 -B scripts/media/android_device_readiness.py \
  --serial "$host_serial" --phase boot --label initial-host \
  --timeout 360 --output "$root/readiness/boot-host"
```

3. 只有 host 返回 0 才启动 client，记录 `client_pid` 后调用：

```bash
python3 -B scripts/media/android_device_readiness.py \
  --serial "$client_serial" --phase boot --label initial-client \
  --timeout 360 --output "$root/readiness/boot-client"
```

4. 删除原独立的 `timeout 360 wait-for-device` / 第二套 360 秒 boot flag 轮询；helper 已覆盖这些等待。动画参数配置及 API/ABI 核对可保留，KEYCODE_MENU 82 不作为就绪依据。现有 `set -euo pipefail` 和 cleanup trap 保持，helper 非零直接阻断启动阶段。
5. 每轮双端检查会在 client 已启动后重新检查 host，覆盖双端共同运行时的状态。不要在 helper 非零后自动循环重启或清除日志后重试同一测试。

建议顺序启动的依据是实际相邻发生的 launcher 与 GMS persistent ANR，以及同时冷启动的配置；这样可以隔离首次启动的干扰并获得分别可审查的健康证据。原日志没有证明 CPU/内存不足是根因，顺序启动的实际效果须由新的同 SHA 云端 run 验证。

### 每轮测试之前

`tests/media/app/android/cloud_pair.py` 的 `main()`：在原 284 行 `try:` 内，原 291 行安装与 identity instrumentation 循环之前，对两个 serial 调用 helper。也可以在 285 行的各类来源 manifest 之前调用。放在 `try` 内可让非零退出进入现有 traceback、收集及 `run-status.json=failed` 路径。

可直接整合的 Python 片段（该文件已有 Path、sys、subprocess）：

```python
helper = Path(__file__).resolve().parents[4] / 'scripts/media/android_device_readiness.py'
for role, serial in [('host', args.host), ('client', args.client)]:
    subprocess.run([
        sys.executable, '-B', str(helper),
        '--serial', serial, '--phase', 'pre-case',
        '--label', f'{args.case}/audio-{str(args.audio).lower()}/{role}',
        '--timeout', '90',
        '--output', str(args.output / 'readiness' / role),
    ], check=True)
```

该调用先于 `enable_host_accessibility`、screenrecord 和任何业务 instrumentation。不得放在已开始授权或媒体会话的中途，也不得在业务失败后调用以自动重跑场景。现有 workflow 的非零场景记录及总 gate 保持失败；就绪失败不能写成 skipped/passed。

`tests/media/android-client/cloud_instrumentation.sh` 若另行接入，调用点为原 15 行证据目录建立之后、原 28–34 行安装和 `logcat -c` 之前。双端 `cloud_pair.py` 不清空 logcat；独立 client 脚本当前会清空，前置诊断必须先完成并留存。此处只适用于同样的 API34 Pixel Google APIs AVD。

## 证据与上传

每次调用的 `result.json` 绑定 repository/source SHA/run ID/attempt/serial/phase/label、kernel boot ID、boot properties、helper 文件摘要、状态和恢复前后 snapshot 索引。snapshot 的 `command_start/command_end` 指向 `commands.json` 的一基命令序号；未完成快照保留起点及已写出的输出。

所有命令记录 argv、时间预算、相对开始时间、退出码或超时/缺工具错误；stdout/stderr 按唯一序号保存。XML、PNG、window、ps 与错误 logcat 作为原始文件保留。`result.files` 记录采集时字节数和 SHA256，`SHA256SUMS` 同时包含 result、命令索引和所有证据。注入 mock 的结果明确标记 `execution=injected-mock`。

将启动目录放在现有 `$RUNNER_TEMP/android-host-pair-evidence/readiness/` 下，将每轮目录放在 case root 内。现有 artifact audit 会递归检查这些文件并在脱敏后刷新各目录 `SHA256SUMS`；最终 artifact 的字节校验使用刷新后的 SHA256SUMS，`result.files` 保留采集时摘要，脱敏改动由 `artifact-secret-audit.json` 说明。保持原 upload_safe、失败上传和最终 seal 流程。

若错误 logcat 记录 `com.google.android.gms.persistent` 等系统服务 ANR，本次结果必须失败。另起新 run / 新 AVD 启动并产生新的 boot ID 后才能重新验收，不能把原失败场景的状态改为通过。

## 本机允许的回归

```bash
python -B tests/media/android-host/test_device_readiness.py --work /absolute/new/scratch/readiness-mocks -v
```

仅使用标准库和注入的设备状态机，整个测试期间真实 `subprocess.run` 被设为报错。42 项覆盖健康交互、精确恢复、PID/窗口/弹窗不匹配、产品与未知 ANR/崩溃、系统服务故障、权限窗口、恢复耗尽、恢复后故障与采证、单一预算、boot/serial/source 绑定、工具失败、完整文件 hash 和本机/self-hosted 拒绝。

实际证据：run `46718540953` / attempt `1` / source `16424e0d7d73e66cf15f9ba39ad5a0b6fe53f54e`，artifact `15532660596`（33834103 字节，SHA256 `6cefb801fd41001eeffdf96433fcaa125931951f0011c36492d35b358a190a3f`）。八场景原 XML 均有同一 launcher ANR 弹窗；原 logcat 同时记录 launcher PID 1087 和 GMS persistent PID 1424 的 ANR。用原 XML/logcat 及明确注入的 window/ps mock 重放，八项均阻断为需要新健康启动；归档没有 window/ps 原始快照，未把 mock 当作历史设备证据。

当前交付状态：纯 Python 回归和原始归档复现通过；真实 ADB/AVD、恢复与同 SHA 全量双端验收等待 owner 接线后的 GitHub-hosted run。
