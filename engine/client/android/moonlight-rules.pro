# SPDX-License-Identifier: AGPL-3.0-only
# 固定上游的私有字段由独立适配层读取；保留输出扩展点及反射访问字段。
-keep class com.limelight.binding.video.MediaCodecDecoderRenderer { *; }
-keep class com.limelight.binding.video.MediaCodecHelper { *; }
