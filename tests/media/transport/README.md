<!-- SPDX-License-Identifier: AGPL-3.0-only -->
# 任务57/63云端六通道传输验收

独立工作流`.github/workflows/media-transport-control2.yml`只在GitHub hosted Ubuntu 24.04执行，矩阵包含完整QUIC和Tailnet。固定Rust 1.100.1、Go 1.27.1、Python 3.12.8、GCC 13.3.0；实际版本与runner镜像版本进入BUILD-INFO。禁止本机编译或运行这些测试。

## 独立入口

检出目录同时包含本次事件完整SHA的Chenova-Oreach和固定`acd6a0291b26f33d301587065ccc170a17cc8417`的Chenova-Ornova。入口验证两仓HEAD及干净状态，再复制源码到新的RUNNER_TEMP目录组装workspace。工作流push/dispatch仅dev2/main2，PR仅同仓dev2→main2；PR检出其head SHA。权限contents:read，Actions固定完整SHA。主代理提交推送后触发；本机未执行此工作流。

```bash
python -B "$GITHUB_WORKSPACE/Chenova-Oreach/tests/media/transport/run_cloud.py" \
  --source "$GITHUB_WORKSPACE" --work "$RUNNER_TEMP/media63-quic" \
  --route quic --oreach-sha "$OREACH_SOURCE_SHA"

python -B "$GITHUB_WORKSPACE/Chenova-Oreach/tests/media/transport/run_cloud.py" \
  --source "$GITHUB_WORKSPACE" --work "$RUNNER_TEMP/media63-tailnet" \
  --route tailnet --oreach-sha "$OREACH_SOURCE_SHA"
```

入口固定工具版本，Tailnet任务始终构建本次原生库。`--include-ignored`执行所有云端用例（包括完整`tailnet_fin_contract_gate`），日志必须含各必测名称、零ignored、零filtered、非空passed。没有跳过FIN选项；只有真实测试成功才记录passed。另运行Go bridge全部真实testcontrol双节点及race测试、C ABI加载/释放检查。

产物在`--work/evidence`：`source-revisions.json`、`sources.tar.gz`、逐文件`sources-sha256.json`、`Cargo.seed.lock`/实际`Cargo.lock`、`go.mod`/`go.sum`、`BUILD-INFO.json`、全部命令与编译/测试日志、`results.json`及`SHA256SUMS`；Tailnet另归档真实SO、两份ABI头、库SHA256和testcontrol退出码。临时认证key与节点身份目录不入归档。testcontrol/DERP/STUN使用官方实现，在CI内驱动两个实际tsnet Node。

独立`Cargo.lock`基于固定Ornova锁及当前Oreach的libloading/windows-link条目，全部140个包的依赖边已静态检查。云端Cargo整理可达图后逐项核对registry版本/来源/checksum，出现未固定条目立即失败；所有编译和测试都使用`--locked`。本机不运行Cargo解析器。

## 已写测试源

- QUIC：六通道并发、4096字节含NUL TCP、FIN后反向响应；0/1/7/64/511/1024/最大UDP载荷；管理端口未占用、六端口持续保留；末路冲突回滚；租约撤销；运行中超MTU携带捕获长度；固定临时源映射、旧generation拒绝、wire ID禁止复用；两个真实认证会话使用同wire编号仍隔离；TCP回压取消和adapter终态。
- tsnet：两个实际Node经过官方testcontrol登录并读取真实peer地址；三路TCP/三路UDP并发、零长度/不同包长、取消释放、三路TCP FIN后的反向4096字节响应；直接Rust→C→Go→netstack验证重复FIN、已取消FIN、FIN后写拒绝、双向EOF、UDP明确拒绝后仍可收发、TCP/UDP真实bind冲突与重绑、部分绑定回滚和租约撤销释放六端口。
- Go：沿用双节点实际身份/TCP/UDP测试，追加拨号/accept两侧FIN及反向响应、冲突分类；独立排队测试验证超时/取消/close/stop，仅排队调度使用net.Pipe，FIN成功必须通过官方两节点用例。
- 单元：冻结封套、拆分/合并TCP头、有界长度、MTU对齐与音频/ENet失败、视频64包/50ms与取消。只由云端入口执行。

## 任务88故障回归

QUIC完整入口现含13项。原六通道回环在两端发送计划的共同边界验收，失败时记录两端MTU及首个路由错误。`quic_faults`增加真实1452/1200非对称UDP路径：client→host完整1404字节媒体包、host→client完整1152字节回包，同时让三条TCP处于已FIN待响应状态，再验收131072字节反向响应。另验证三条TCP由服务端先FIN后客户端继续上传。接收边界遵从Ornova接收资源上限，实际发送及运行中超MTU的终止行为保留；原四项代理PMTU与四项Ornova PMTU继续运行。

Tailnet批准入口现含11项（consent 4、control 1、faults 4、transport 2）。peer移除通过官方testcontrol `PeersRemoved`逐端下发，记录排队回执和原生snapshot中的实际移除，随后只轮询旧lease检查后台撤销，再验证owner/binding失效。两端原8秒/5秒门禁保留。独立单边移除用例保留未获netmap更新一端的原40秒保活边界，允许45秒观测；不会把无法穿过已删除WireGuard peer的FIN当作必达通知。两端正常保活65秒、明确同意、控制流及六通道FIN验收继续执行。

新增日志使用`--show-output`保存实际边界与移除耗时；上述结果须在含任务88修改的新SHA上由GitHub托管runner产生。Tailnet交付记录会在原五项六通道socket门禁后停止该阶段testcontrol，再调用同一`tailnet_media_cloud.py`真实云端入口，完整重跑双方媒体批准、控制流、四项故障/peer移除和两项媒体传输共11项用例。该入口的result、四份case原始日志、testcontrol日志及内层SHA256清单被嵌入Tailnet交付artifact；发布验收逐项检查case、源码SHA、run/attempt和哈希。独立`tailnet-consent` job仍保留，供CI单独定位失败。

## 1%丢包/乱序fixture

`udp_impairment.py`透明转发真实外层UDP，默认双向各1%丢包、1%延迟乱序（25ms），稳定保留每个来源的上游socket；最多64来源和1024排队包。参数允许清零或提高比例。不会自行重传、生成帧或生成IDR事件。

```bash
python -B "$GITHUB_WORKSPACE/Chenova-Oreach/tests/media/transport/udp_impairment.py" \
  --listen 127.0.0.3:48050 --target 127.0.0.1:48050 \
  --loss 0.01 --reorder 0.01 --delay-ms 25 --duration 180 \
  --ready "$RUNNER_TEMP/media57-relay-ready.json" \
  --output "$RUNNER_TEMP/media57-impairment.json"
```

独立同runner测试时，Ornova listener绑定`127.0.0.1:48050`，创建邀请前将advertise IP设为`127.0.0.3`，使邀请保留同端口并走此fixture。fixture须先就绪，再启动client；不修改签名邀请。跨云端机器把listen换为runner允许的UDP接口、target换为真实host，邀请发布fixture可达地址。

真实common-c+Sunshine回归由媒体装配入口连接该已批准session及本适配器，运行至少120秒；同时保存连续FramePresented、实际播放计数、host输入反馈以及丢包后的IdrRequested与恢复帧时间线。上层`run_e2e.py --case windows-loopback --route quic`在本轮检出中不存在，不能提供伪造可运行路径；由媒体构建/装配owner接入后执行。Android双AVD使用真实UDP转发，经10.0.2.2连接外层QUIC；adb TCP forward不能替代。这里的socket字节往返不生成或代替上述媒体证据。
