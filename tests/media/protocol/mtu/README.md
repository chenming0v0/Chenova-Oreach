<!-- SPDX-License-Identifier: AGPL-3.0-only -->
# 固定上游与标准 QUIC 的 MTU 验证

仅 GitHub 托管云端编译/运行。本目录的 `check_sources.py` 只读文件和计算哈希，可本机执行。所有运行证据必须绑定本次提交与 Actions run；尚未运行不能记为通过。

## 包长合同

`upstream-evidence.json`记录已按共享锁校验的四份官方归档SHA256、固定revision及12份关键文件SHA256。Sunshine `738edb646494753fed1a4e4155389ae8e6e11fba`、common-c `b618ef257573b49d779ed8bf47ff1f46deca7154`、Opus `22244de5a79bd1d6d623c32e72bf1954b56235be`、ENet `98dbb897ac4a7208038e0782cddedf89dcf0723a`。

- Sunshine启用CBR、LOWDELAY、48000Hz；common-c高质量环绕5ms，普通5/10ms。最高合法组合7.1高质量2048kbps/5ms产生至多1280字节Opus，多流长度头包含在内。
- PKCS#7完整块额外填充：1280→1296；数据RTP头12，FEC另有12字节，所以音频数据1308、FEC1320字节UDP。源中的1400分别是Sunshine编码缓冲与common-c接收缓冲，不能当成编码长度。
- 固定Moonlight ENet分支 `include/enet/enet.h:215` 默认 **900**，由CONNECT/VERIFY_CONNECT取双方较小MTU，原生发送/可靠分片遵守peer->mtu。报告66将其写为1400有误。当前Windows装配的1400要求作为保守界限保留，本测试也显式配置1400证明该能力。
- Ornova初始UDP1200，Quinn标准PMTU上探1452、minimum_change=1；默认8字节CID时DATAGRAM=1414。Oreach10字节封套后容纳1400。更小路径保留真实失败，不能把UDP路径MTU直接当DATAGRAM容量。

## 固定库真实执行

在已经通过共享来源锁校验的构建目录运行；需要云端CMake、C编译器及OpenSSL开发库：

```bash
python -B Chenova-Oreach/tests/media/protocol/mtu/run_cloud.py \
  --sources "$VERIFIED_SOURCES" --work "$RUNNER_TEMP/mtu73-upstream"
```

脚本先核对关键源码hash，再编译固定Opus、ENet与两个测试。`audio.c`调用实际Opus编码静音、脉冲、噪声，覆盖各声道/码率/合法帧长，再调用OpenSSL AES-CBC得到实际密文长度，使用上游RTP/FEC结构大小计算UDP界限，要求观察到1320极值。这里验证编码与加密后的长度，实际Sunshine UDP另由抓包验收。`enet.c`创建两个真实ENet端点，通过原生intercept观测完整UDP：默认900对服务端1400、双方1400、客户端576对1400；两方向发送8192字节消息，由原生ENet可靠分片并完整还原，要求实际最大UDP恰好等于协商MTU。未重写分片或加密算法。

产物：configure/build/test日志、`result.json`包含来源、每个测试源hash、Actions运行ID、退出码及实际测量行。失败会保留`passed=false`。这些证据的`media_presented=false`。

## 真实 QUIC 与代理

主流程先将Oreach跨仓固定rev和门禁常量更新为本次Ornova提交。在既有`media-transport-control2.yml`运行quic矩阵，`tests/media/transport/run_cloud.py`已要求新增四项代理测试及四项Ornova PMTU测试全部存在且通过，仍执行原有FIN/撤销/读者回归。

也可在GitHub托管云端Ornova检出单独执行：

```bash
cargo +1.100.1 test --locked -p ornova --test media --test media_mtu -- --show-output --test-threads=1
```

PMTU测试通过真实UDP限长转发器丢弃超限整包，既不改变正文，也不自行分片。覆盖IPv4/IPv6默认1452、降低到1400/1200、双向不对称、建立后收缩到1200；检查Quinn实时返回值、1320/1400加封套的实际字节交付、超限错误以及标准黑洞回退。这里的UDP限长转发是路径黑洞夹具，不能代替真实网卡MTU和最终媒体呈现验收。

## 真实 Sunshine 包长与首帧

使用任务66正式双云端Windows入口建立真实媒体会话，分别执行stereo/5.1/7.1，7.1使用视频码率至少HIGH_AUDIO_BITRATE_THRESHOLD（common-c中15000kbps）并确认真实host日志为2048kbps/5ms；声音设备需支持对应布局。每次持续至少30秒，保留真实FramePresented、played计数、关闭和重连结果。默认muted测试不足以验收最高音频档。

在GitHub云端用Npcap/dumpcap或tcpdump对真实host的loopback媒体端口及正式QUIC端口抓全长pcap。Linux命令示例（设备与QUIC端口使用本次实际值）：

```bash
tcpdump -i any -s 0 -w "$RUNNER_TEMP/media73.pcap" 'udp and (port 47998 or port 47999 or port 48000 or port 50000)'
python -B Chenova-Oreach/tests/media/protocol/mtu/check_capture.py \
  --pcap "$RUNNER_TEMP/media73.pcap" --base 47989 --quic-port 50000 \
  --require-audio-peak 1320 --output "$RUNNER_TEMP/media73-lengths.json"
```

抓包进程在该次会话停止后正常结束，再解析文件。Windows通过`dumpcap -D`选择实际loopback与外网适配器，用同一显示过滤范围和完整snaplen抓包。仅公开长度JSON、来源hash及呈现证据；抓包原文件留在私有云端产物。解析器要求实际视频、控制、RTP音频数据及FEC齐全，拒绝截断包；7.1高质量必须真的出现1320字节FEC包。若抓的是其他声道档，省略`--require-audio-peak`，但仍检查上界。

进一步在真实云端两机接口设IP MTU1500与1400/1280，分别重复正式入口；1500必须真实首帧/音频通过，较小网络应在构造等待上限后报告`mtu_unsupported`且能取消、释放资源。只完成QUIC协商、TCP/UDP回环或此处长度检查均不能认领媒体首帧。
