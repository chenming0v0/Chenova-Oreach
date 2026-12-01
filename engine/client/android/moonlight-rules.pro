# SPDX-License-Identifier: AGPL-3.0-only
# 字节保留的上游没有事件扩展点；以下字段由独立适配层按固定版本读取。
-keep class com.limelight.binding.video.MediaCodecDecoderRenderer { *; }
-keep class com.limelight.binding.video.MediaCodecHelper { *; }
