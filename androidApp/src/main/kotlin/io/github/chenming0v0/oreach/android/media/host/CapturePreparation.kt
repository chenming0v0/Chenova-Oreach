// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.DisplayMetrics
import org.json.JSONArray
import org.json.JSONObject

/** 查询本机真实编码器与权限；实际configure/start仍由HostCaptureBridge.prepare完成。 */
internal object CapturePreparation {
    fun capabilities(context: Context, metrics: DisplayMetrics, rotation: Int): String {
        val codec = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals("video/avc", true) } && runCatching {
                val caps = info.getCapabilitiesForType("video/avc")
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats &&
                    caps.videoCapabilities?.areSizeAndRateSupported(1280, 720, 30.0) == true &&
                    caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline }
            }.getOrDefault(false)
        } ?: error("capture_unavailable: 没有支持720p30 Baseline的H264 Surface编码器")
        val audio = Build.VERSION.SDK_INT >= 29 && context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val inputMappable = DisplayInputGeometry.isMappable(
            Build.VERSION.SDK_INT, metrics.widthPixels, metrics.heightPixels,
            metrics.widthPixels, metrics.heightPixels, defaultDisplayRequested = true,
        )
        val input = inputMappable && RemoteAccessibilityService.current != null
        return JSONObject().apply {
            put("compiled", true); put("available", true); put("reason", JSONObject.NULL); put("max_sessions", 1)
            put("permissions", JSONArray().put(JSONObject().put("name", "media_projection").put("state", "granted"))
                .put(JSONObject().put("name", "record_audio").put("state", if (audio) "granted" else "required"))
                .put(JSONObject().put("name", "accessibility").put("state", if (input) "granted" else "required")))
            put("codecs", JSONArray().put(JSONObject().put("codec", "h264").put("max_width", 1280).put("max_height", 720).put("max_fps", 30)
                .put("bit_depths", JSONArray().put(8)).put("hdr", false).put("hardware", Build.VERSION.SDK_INT >= 29 && codec.isHardwareAccelerated)
                .put("implementation", codec.name)))
            put("input", JSONObject().apply {
                for (name in listOf("relative_mouse", "absolute_mouse", "mouse_buttons", "scroll", "text", "tap", "drag", "global_back", "global_home")) put(name, input)
                for (name in listOf("raw_keyboard", "touch")) put(name, false)
                put("requires_accessibility", true)
            })
            put("audio", JSONObject().put("playback", false).put("system_capture", audio).put("modes", JSONArray().put("muted").apply { if (audio) put("stereo") })
                .put("sample_rates", JSONArray().apply { if (audio) put(48000) }))
            put("displays", JSONArray().put(JSONObject().put("display_id", "android-default").put("name", "Android Screen")
                .put("x", 0).put("y", 0).put("width", metrics.widthPixels).put("height", metrics.heightPixels)
                .put("rotation_degrees", rotation * 90).put("scale_milli", (metrics.density * 1000).toInt()).put("virtual_display", false).put("input_mappable", inputMappable)))
        }.toString()
    }
}
