# 固定 Sunshine 接缝来源

`0001-oreach-controlled-host.patch` 基于 SunshineStream/Sunshine
`738edb646494753fed1a4e4155389ae8e6e11fba`。上游修改文件保留 Sunshine 的 GPL-3.0 许可和原始版权；完整 LICENSE、对应源码及补丁必须随源码资产交付。

补丁处理私有 appdata、上游随机管理凭据、Unicode 路径 manifest、GDI 输出身份、WM_CLOSE 进入既有停止路径、无密钥的客户端关联标记，以及 integration3 同批准流生命周期、精确模式探测和实际编码配置观察。探测复用原设备/session/IDR路径；RTSP分配前校验当前模式表。GameStream、加密、输入解析、采集及编码仍由上游实现。协议、边界与云端入口见 [STREAM-MODES.md](STREAM-MODES.md)。

新增私有命名管道和session ledger仅关联当前进程、原配对客户端与一次性许可。旧session依原stop/join和input::reset回收，并在RTSP slot擦除后报告joined；编码观察仍读取原AVCodec/NVENC成功会话。410的`std::string(encoder.name)`修复保留。无父进程接线文件的既有直连入口继续使用普通生命周期，不宣告流切换能力。

Rust 调度、测试窗口及独立工具为 Oreach 新实现，SPDX 为 AGPL-3.0-only。
