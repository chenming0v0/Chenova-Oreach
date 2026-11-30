# Windows 音频音量与副屏云端验收

这些入口只允许在主流程安排的 GitHub hosted Windows x64 runner 执行。本机不得构建/启动它们。

## SDL/Opus 播放音量

```powershell
python tests/media/windows/run_cloud.py `
  --build "$env:RUNNER_TEMP/oreach-volume95" `
  --prefix C:/cloud/media-prefix `
  --runtime-bin C:/msys64/ucrt64/bin `
  --output "$env:RUNNER_TEMP/oreach-volume95-evidence"
```

脚本拒绝本机和非 GitHub hosted runner，构建原生 Windows media sink 和 `audio_volume_smoke.exe`，再用真实 SDL 音频设备喂入 Opus stereo 数据。验收覆盖实际播放计数、把音量设为 0 后清掉待播包与 PCM、恢复音量后继续播放、旧 generation 拒绝及 stop/cleanup join。证据写入 `audio-volume-native.json` 和 `volume-evidence.json`。音频设备缺失时测试失败，不用 mock 或静音替代。

## WASAPI loopback hosted 真实录音

仅在 GitHub hosted Windows x64 runner 执行；测试从 `eMultimedia` render endpoint 的真实 WASAPI loopback 读取固定 48kHz 双声道、440Hz PCM 刺激。刺激使用 50 芯片伪随机包络（每芯片 40ms），回录按实际 WASAPI mix format 解码 IEEE float32/64 或 PCM 8/16/24/32，再对真实采样分别做带包络的正余弦最小二乘匹配；测试遍历启动偏移、粗搜 437–443Hz，并以 0.05Hz 步长细搜峰值。左右声道都须通过：频率误差≤2Hz、峰值振幅≥0.01、编码波形相关≥0.92、SNR≥8dB，且至少捕获完整2秒刺激。静音、异频、无编码包络的440Hz背景及单声道/缺失声道都拒绝。逐声道频率、振幅、RMS、SNR、相关和样本摘要输出到 Actions 日志，也可写入 `$env:OREACH_WASAPI_EVIDENCE` 指定的 JSON 文件。`media-control2.yml` 的独立 `windows-wasapi-tone` GitHub-hosted Windows job 会自动执行这个 ignored 测试；最终 `windows-media-gate` 依赖该 job。job 以 `BUILD-INFO.json` 记录 run/attempt、源码 SHA、测试源码及 Cargo.lock 哈希，并校验回录 JSON、两声道门槛和采样时长。成功与失败都会上传 `media-wasapi-tone-<run_id>-<run_attempt>` artifact，其中包括初始与最终 collection-state、测试日志、可用的原始回录 JSON、BUILD-INFO 和验证结果。

```powershell
$env:OREACH_WASAPI_EVIDENCE = "$env:RUNNER_TEMP/wasapi-loopback-recording.json"
rustup toolchain install 1.100.1 --profile minimal --target x86_64-pc-windows-msvc
cargo +1.100.1 test --manifest-path engine/Cargo.toml --locked --target x86_64-pc-windows-msvc `
  -p oreach-host-windows cloud_wasapi_loopback_records_stereo_test_tone -- --ignored --nocapture
if ($LASTEXITCODE -ne 0) { throw '真实 WASAPI loopback 录音失败' }
$evidence = Get-Content $env:OREACH_WASAPI_EVIDENCE -Raw | ConvertFrom-Json
if ($evidence.status -ne 'passed' -or $evidence.source_sha -ne $env:GITHUB_SHA -or $evidence.run_id -ne $env:GITHUB_RUN_ID) { throw 'WASAPI 证据状态或 SHA/run 绑定不匹配' }
if (@($evidence.channel_analysis).Count -ne 2) { throw '必须保留左右声道独立结果' }
foreach ($channel in $evidence.channel_analysis) {
  if (!$channel.accepted -or [math]::Abs($channel.frequency_hz - 440) -gt 2 -or $channel.peak_amplitude -lt 0.01 -or $channel.coded_waveform_correlation -lt 0.92 -or $channel.snr_db -lt 8) { throw "WASAPI 声道 $($channel.channel) 未通过目标音验证" }
}
```

生产能力探测与录音测试使用相同的 `eMultimedia` 默认输出端点。探测失败（包括访问拒绝、没有可用双声道格式或 capture service 错误）仍将 host 能力降为 muted；该探测不会增加 Sunshine 的采样统计。测试结果须与同 SHA 的 Windows 构建证据一起保存。

## helper 虚拟显示 lease 和拓扑恢复

先由 cloud 包装步骤把已验签 `oreach-vdd.exe` 与原始固定签名驱动包放入 `$OREACH_MEDIA_INSTALL_ROOT/resources/media/virtual-display/`，其中 `asset-hashes.json` 是同一发行包生成的 helper 文件 hash。helper 必须有 Windows Authenticode 有效签名；未签名云端构建物会在提权前被拒绝。再在专用 GitHub hosted Windows x64 设备任务设置：

```powershell
$env:OREACH_VDD_RUN_DEVICE_TEST = 'true'
$env:OREACH_MEDIA_INSTALL_ROOT = 'C:/cloud/oreach-install'
$env:OREACH_VDD95_EVIDENCE = "$env:RUNNER_TEMP/vdd95-evidence.json"
cargo test --manifest-path engine/Cargo.toml -p oreach-ffi `
  cloud_signed_helper_adds_one_real_display_and_recovers_original_topology -- --ignored
```

测试安装前核对 helper hash/Windows 签名及驱动成员 hash/签名；仅在本次明确设备任务中管理员安装固定驱动。随后启动常驻 broker/helper lease，要求 helper 返回本次真实 GDI `display_id`，重新枚举确认新增输出，发送 stop，验证退出和原显示输出集合完全恢复，最后只卸载固定 hash 对应的驱动包。证据记录 hosted run、source SHA、GDI ID、恢复前后清单与卸载状态。

当前 `virtual-display/source-manifest.json` 仍标记 `production_installable=false`；现存 helper workflow 只生成未签名 helper，不能满足这个正式运行入口的 Authenticode 门槛。主流程需要先提供经过签名的发行 helper 及其封存资产清单；此条件通过后，才可执行专用真实设备命令。
