# 上游缝合方案（Sunshine / moonlight-embedded）

本文件规定 `engine/client`（控制端）与 `engine/host`（被控端）在 M2 引入上游代码时的
模块边界、许可标注与改造原则。M1 只落骨架，不迁移任何上游代码。

## 许可边界

| 来源 | 许可 | 处理方式 |
|---|---|---|
| Sunshine | GPL-3.0 | 二改文件保留 GPLv3，文件头 `// SPDX-License-Identifier: GPL-3.0-or-later`，保留原版权声明 |
| moonlight-embedded | GPL-3.0 | 同上 |
| 本项目自研粘合代码 | AGPL-3.0 | 文件头 `// SPDX-License-Identifier: AGPL-3.0-or-later` |
| miuix（UI 依赖） | Apache-2.0 | 依赖引入，不改源码 |

整体对外分发遵循 AGPL-3.0；GPLv3 部分的组合与再授权依据 GPLv3 第 13 条处理。

## 控制端（client，源自 moonlight-embedded）

上游位置：`.temp/moonlight-embedded`。

规划目标结构：

```
engine/client/src/
├── protocol/        # Limelight 协议层（控制/视频/音频/输入通道）
├── decoder/         # 解码抽象（Windows: D3D11VA / Android: MediaCodec）
├── input/           # 键鼠/手柄采集与回传
└── session/         # 会话生命周期，对接 Ornova 会话与 tunnel 端点
```

迁移规则：

1. 只搬协议与解码必需文件，剔除 SDL/嵌入式平台绑定；
2. 平台差异收敛在 `decoder/` 与 `input/` 的 windows/android 子模块；
3. 所有迁移文件头部替换为 GPLv3 SPDX 标注并保留上游版权行；
4. 与 Ornova 的接口只在 `session/` 层出现，协议层不感知传输方式。

## 被控端（host，源自 Sunshine）

上游位置：`.temp/Sunshine`。

规划目标结构：

```
engine/host/src/
├── capture/         # DXGI 桌面采集（Windows）
├── encode/          # NVENC / AMF / QSV 编码封装
├── input/           # 注入（SendInput / 驱动预留）
└── session/         # 会话服务，对接 Ornova 会话与 tunnel 端点
```

迁移规则：

1. 先裁出采集+编码最小闭环，剥离 Web UI、配对、服务安装等 M3 内容；
2. 编码器抽象统一为一个 trait，平台实现放子模块；
3. 所有迁移文件头部替换为 GPLv3 SPDX 标注并保留上游版权行。

## 与 Ornova / tunnel 的边界

- `session/` 通过 `mofo-tunnel::Tunnel` 拿到对端 UDP 端点；
- Ornova 负责报文、握手与加密，client/host 不直接触碰密钥与报文头；
- 流媒体数据只在 Ornova `DATA` 报文载荷内传输（M2 定义分片策略）。
