# Oreach Engine 许可与来源

Copyright (C) 2026 Chenova contributors.

本目录自有Rust、Python与构建代码采用GNU Affero General Public License v3.0 only，SPDX标识为AGPL-3.0-only。许可证全文见仓库根目录LICENSE，CI分发复制为licenses/AGPL-3.0.txt。网络交互和二进制分发按许可证提供对应源码。

本版依赖Chenova-Ornova（AGPL-3.0-only）处理设备身份、公开身份、业务授权和标准STUN，传输安全由Quinn/rustls的QUIC v1/TLS1.3负责。引擎未复制Moonlight、Sunshine、Tailscale代码；client/、host/、tunnel/保留后续集成边界。未来集成GPLv3上游时保留原许可及版权，组合部分遵循GPLv3/AGPLv3第13条，不能把原GPL代码改标为AGPL。

第三方库依各自许可使用。UniFFI为MPL-2.0，Reqwest为MIT OR Apache-2.0，rustls为Apache-2.0 OR ISC OR MIT，ring包含ISC/MIT/OpenSSL来源。以解析后的Cargo元数据和依赖内许可证为准。CI自动归档准确版本的依赖源码、原许可证及DEPENDENCIES.json，随原生库分发；engine-source.tar.gz包含本目录构建及测试源码，Ornova实现包含于dependency-sources.tar.gz。主代理发布完整应用时仍需合并平台、UI及其依赖的许可与对应源码。
