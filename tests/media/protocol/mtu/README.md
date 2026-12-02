<!-- SPDX-License-Identifier: AGPL-3.0-only -->
# 固定生产包上界与真实传输门禁

来源证明绑定六份固定上游归档、生产源码、Windows/Android/公共客户端受控补丁的实际结果。`check_sources.py`在内存严格应用补丁，核对全部before/after、音频广播/视频分片段和两平台真实requirements。来源变化、缺文件、补丁上下文漂移都会拒绝，必须先审阅包化上下文再更新`upstream-evidence.json`。审定基线为`0fbcc7ce305cd87f85e3701953aa58b274c89536`，沿431证明及433新补丁复审。

所有长度均先明确观测层。完整上游UDP负载的生产上界：host→client视频1040，音频数据1308/FEC1320，双向控制900；client→host的视频/音频PING为4或20。视频P固定1024，生产requirements保留64余量，audio1320/control900。v1/v2封套分别10/18；共同最低应用DATAGRAM容量为1330/1338。真实1414容量下运行期payload1396可、1397拒绝；1338容量下1320可、1321拒绝。原通用1400/1400的v2 1414拒绝/1418通过仍保留。

## 来源与文件回归

本机仅可执行文件/hash/内存校验：

```text
python -B tests/media/protocol/mtu/test_evidence.py
python -B tests/media/protocol/mtu/check_sources.py --sources <原始未打补丁来源> --output <来源结果JSON>
```

传输workflow的quic矩阵调用`sources_cloud.py`，按共享锁下载六份原始归档，再运行同一来源门禁并归档`production-sources.json`和`packet-bound-sources.tar.gz`。JSON绑定本次source SHA/run/attempt、归档size/hash、生产源码和补丁后实际摘要；它证明包长来源，`native_executed=false`。Windows实际FFmpeg包中的Opus、Android固定Opus构建配方和双端ENet来源均受约束，最终二进制实际链接仍由产品构建清单确认。

## 固定库真实执行

原`audio.c`与`enet.c`、CMake目标和原断言保持。Opus真实编码覆盖九种合法声道/码率/帧长、静音/脉冲/噪声，真实OpenSSL CBC包含整块额外padding，要求FEC长度极值1320。ENet两真实端点以900/1400/576协商，双向传输8192字节可靠消息，要求双方完整UDP极值等于协商MTU。

在真正GitHub hosted Ubuntu执行：

```bash
python -B scripts/media/protocol_mtu.py \
  --work "$RUNNER_TEMP/protocol-mtu-438" --cache "$RUNNER_TEMP/protocol-mtu-archives"
```

需要CMake、C编译器及OpenSSL开发包。`native_evidence.py`逐项验证九档、三种双向ENet与两个CTest完整通过；缺档、重复、错边界、skipped或汇总不全均失败。`result.json`包含实际方法和测量行，`BUILD-INFO.json`绑定source/run/attempt。该原生入口属于父`media-control2.yml`接线；`media-transport-control2.yml`执行Rust QUIC/Tailnet和来源门禁。

## 抓包映射与封套层

`check_capture.py`要求完整专用媒体pcap、同次生产来源门禁结果、端点映射和原始端点观测JSONL。原始端点日志由实际会话/路由观测输出，字段不能从请求配置推定。每条记录结构如下（值须来自本次实际观测）：

```json
{
  "kind": "observed-media-endpoint",
  "source_sha": "完整40位提交SHA",
  "run_id": "实际运行ID",
  "run_attempt": "实际attempt",
  "flow": {
    "src": {"address": "实际源IP", "port": 49152},
    "dst": {"address": "实际目的IP", "port": 48000},
    "direction": "host_to_client",
    "channel": "audio",
    "layer": "upstream_udp"
  }
}
```

映射JSON为`schema:1`、`kind:"observed-media-endpoint-map"`，含相同`source_sha/run_id/run_attempt`、`pcap_sha256`、`endpoint_log:{"path":"相对映射的日志路径","sha256":"原字节hash"}`和`flows:[{"line":1,"flow":<对应日志中完整flow对象>}, ...]`。每条flow必须逐字段匹配所引用的一基日志行；缺失或重复映射均拒绝。代理两侧分别使用实际IP与临时/固定端口建立方向映射。

`layer`只接受：

- `upstream_udp`：原始完整GameStream UDP负载。
- `oreach_v1`：实际解密后的应用DATAGRAM/可见UDP封套，另需实际`wire_media_id`，验证版本、通道及10字节头后检查上游负载。
- `oreach_v2`：同上，另需实际`revision`，按18字节头校验。
- `outer_quic`：真实加密QUIC UDP，`channel:null`，仅按1452外层上限检查；不能从密文推定音频/视频。

pcap只包含有映射的媒体流；所有UDP都必须有唯一映射，映射中的每条flow均须出现。IPv4/IPv6、完整snaplen和UDP长度必须一致。必须观察到双向视频、双向音频（host数据与FEC分别检查）、双向控制；只抓到外层QUIC不能满足产品包上界验收。

```bash
python -B tests/media/protocol/mtu/check_capture.py \
  --pcap "$RUNNER_TEMP/media.pcap" --mapping "$RUNNER_TEMP/endpoint-map.json" \
  --source-evidence "$RUNNER_TEMP/production-sources.json" --source-sha "$GITHUB_SHA" \
  --require-audio-peak 1320 --output "$RUNNER_TEMP/packet-lengths.json"
```

最高档验收要求实际1320 FEC观测；普通档可省略`--require-audio-peak`，全部上界和必需通道仍检查。捕获层与通道、wire ID或revision不匹配会明确失败。原始pcap和端点日志保留于私有云端证据，公开结果仅含长度、来源hash和运行身份。

## 真实Rust传输

438新增生产预算2项、真实双向QUIC1项。stream_epoch目标共15项：budget3、quic9、tailnet3；过滤数量分别12/6/12。保留424全部方法，库4项；原QUIC13/PMTU4/Tailnet5及FIN、consent保持。QUIC合计33次Rust测试，Tailnet主路由15次，consent与Go另外计数。

新QUIC测试通过真实两端代理逐字节交付20/900/1040/1308/1320、1321和1396，并分别验证两方向1397会话级拒绝、无交付和端口回收。它使用明确标注的payload fixture验证传输容量，实际Opus最高档、视频分片/加密和媒体呈现由父最终媒体矩阵验收。
