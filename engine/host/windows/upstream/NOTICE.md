# 固定 Sunshine 接缝来源

`0001-oreach-controlled-host.patch` 基于 SunshineStream/Sunshine
`738edb646494753fed1a4e4155389ae8e6e11fba`。上游修改文件保留 Sunshine 的 GPL-3.0 许可和原始版权；完整 LICENSE、对应源码及补丁必须随源码资产交付。

补丁仅处理私有 appdata、上游随机管理凭据、Unicode 路径 manifest、GDI 输出名映射、WM_CLOSE 进入既有停止路径、无密钥的客户端关联标记及版本接缝标记。GameStream、加密、输入解析、采集及编码仍由上游实现。

Rust 调度、测试窗口及独立工具为 Oreach 新实现，SPDX 为 AGPL-3.0-only。
