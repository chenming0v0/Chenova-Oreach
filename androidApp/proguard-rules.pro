# SPDX-License-Identifier: AGPL-3.0-only
-keep class io.github.chenming0v0.oreach.ffi.** { *; }
-keep class com.sun.jna.** { *; }
-keep class io.github.chenming0v0.oreach.android.media.RegistryNative { *; }
-keep class io.github.chenming0v0.oreach.android.media.host.HostCaptureBridge { public *; }
-keep class io.github.chenming0v0.oreach.media.host.HostNativeEvents { *; }
-keep class io.github.chenming0v0.oreach.media.client.NativeBridge { *; }
-keep class io.github.chenming0v0.oreach.media.client.CodecSelector { *; }
-keep class io.github.chenming0v0.oreach.media.client.CodecDecoder { *; }
-keep class io.github.chenming0v0.oreach.media.client.AudioOutput { *; }
# 月光反射入口；与 engine/client/android/moonlight-rules.pro 同源，防止变体未继承该文件时类名/字段被移除。
-keep class com.limelight.binding.video.MediaCodecDecoderRenderer { *; }
-keep class com.limelight.binding.video.MediaCodecHelper { *; }
-keepclasseswithmembernames class * { native <methods>; }
# JNA 的 AWT 辅助代码在 Android 上无对应实现，R8 缺少 java.awt 类时仅告警
-dontwarn java.awt.**
# Shizuku 通过类名和 Context 构造器创建独立输入服务。
-keep class io.github.chenming0v0.oreach.android.media.host.input.InputUserService { *; }
-keep class io.github.chenming0v0.oreach.android.media.host.input.IHostInputService$* { *; }
-keep interface io.github.chenming0v0.oreach.android.media.host.input.IHostInputService { *; }
-keep class rikka.shizuku.ShizukuProvider { *; }
# 外部特权管理器按完整类名创建服务。
-keep class io.github.chenming0v0.oreach.android.privileges.RootInputService { *; }
-keep class io.github.chenming0v0.oreach.android.privileges.DevicePolicyUserService { *; }
-keep class io.github.chenming0v0.oreach.android.privileges.IDevicePolicyService$* { *; }
-keep interface io.github.chenming0v0.oreach.android.privileges.IDevicePolicyService { *; }
# 跨进程截屏 Binder 协议与应用一起保留。
-keep class io.github.chenming0v0.oreach.android.media.host.capture.IPrivilegedCaptureService$* { *; }
-keep interface io.github.chenming0v0.oreach.android.media.host.capture.IPrivilegedCaptureService { *; }
