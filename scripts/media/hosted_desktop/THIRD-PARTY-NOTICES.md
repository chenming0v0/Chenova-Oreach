# 云端临时桌面工具

## VB-CABLE Pack46

来源：https://download.vb-audio.com/Download_CABLE/VBCABLE_Driver_Pack46.zip 。版权所有者 Vincent Burel；许可为 VB-Audio donationware，官方许可：https://vb-audio.com/Services/licensing.htm 。本任务沿用 D016 的临时 GitHub-hosted 环境评估，不将驱动放入产品或 Release。原包 readme 会原样保存到音频准备证据。持续 CI 的许可落实沿用 D016 既有记录，不能将本次评估视为无限部署许可。

固定 archive SHA-256、长度、厂商安装器与微软 CAT 签名者见 audio-source.json。安装及驱动库校验复用根仓 scripts/cloud_audio 的已验实现；只在临时 VM 运行，不修改信任根、签名或启动策略。

## Tesseract 5.5.0

官方 release：https://github.com/tesseract-ocr/tesseract/releases/tag/5.5.0 。官方发行的 Windows 安装器由 UB Mannheim 构建；固定版本 5.5.0.20241111，GPL 相关依赖与通知随官方安装目录保留在临时 VM，许可文件及来源信息复制到证据。

Tesseract 使用 Apache-2.0，官方源码和 LICENSE 随固定源码包保存到证据；Leptonica 1.85.0 使用 BSD-2-Clause，其完整源码及 leptonica-license.txt 同样保存。安装器、源码包及语言数据的版本/URL/hash 见 ocr-sources.json。OCR 只识别实际 renderer BMP，不生成媒体通过结果。
