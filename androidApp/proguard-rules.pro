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
-keepclasseswithmembernames class * { native <methods>; }
# JNA 的 AWT 辅助代码在 Android 上无对应实现，R8 缺少 java.awt 类时仅告警
-dontwarn java.awt.**
