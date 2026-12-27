<!-- SPDX-License-Identifier: AGPL-3.0-only -->
# QUIC 传输测试

`ci.yml` 在相关路径变更时调用 `media-transport-control.yml`。Ubuntu 24.04 检出当前 Oreach 和工作流固定的 Ornova，使用 `run_cloud.py` 运行 QUIC 传输回归。组网隧道的双节点测试由 `tunnel-control.yml` 独立执行。

- QUIC 运行传输单元测试、固定包预算、双向 TCP 和 UDP、FIN、回压取消、路由隔离、流切换、非对称路径与 PMTU 回归。
- Rust 命令使用锁定依赖。测试日志保留在运行器临时目录，用于核对实际执行的方法和退出状态。独立的 Go 双节点和 ABI 测试由 `tunnel-control.yml` 执行。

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
