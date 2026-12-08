// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import io.github.chenming0v0.oreach.domain.StreamResolution
import io.github.chenming0v0.oreach.android.media.host.input.HostInputKind
import android.content.Context
import android.content.pm.PackageManager
import io.github.chenming0v0.oreach.media.host.EncoderSelection
import android.os.Build
import android.util.DisplayMetrics
import org.json.JSONArray
import org.json.JSONObject

/** 查询本机真实编码器与权限；实际configure/start仍由HostCaptureBridge.prepare完成。 */
internal object CapturePreparation {
    fun encoderForDisplay(width: Int, height: Int): Pair<StreamResolution, android.media.MediaCodecInfo> {
        val native = StreamResolution(width, height)
        for (size in listOf(native, StreamResolution.compatibility).distinct().filter { it.valid }) {
            val codec = EncoderSelection.candidates(size.width, size.height, EncoderSelection.DEFAULT_FPS,
                EncoderSelection.DEFAULT_BITRATE_KBPS * 1000, null).firstOrNull()
            if (codec != null) return size to codec
        }
        error("capture_unavailable: 没有支持当前显示尺寸或兼容尺寸的 H.264 编码器")
    }

    fun capabilities(context: Context, metrics: DisplayMetrics, rotation: Int, sourceRefreshRate: Float, inputKind: HostInputKind, privileged: Boolean = false, audioAvailable: Boolean? = null): String {
        val (size, codec) = encoderForDisplay(metrics.widthPixels, metrics.heightPixels)
        val audio = audioAvailable ?: (Build.VERSION.SDK_INT >= 29 && context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val inputMappable = DisplayInputGeometry.isMappable(Build.VERSION.SDK_INT, CaptureGeometry(
            size.width, size.height,
            if (!privileged && Build.VERSION.SDK_INT >= 34) 0 else metrics.widthPixels,
            if (!privileged && Build.VERSION.SDK_INT >= 34) 0 else metrics.heightPixels,
            metrics.widthPixels, metrics.heightPixels, rotation, 0, aspectFit = privileged))
        val input = inputMappable && inputKind != HostInputKind.VIEW_ONLY
        return JSONObject().apply {
            put("compiled", true); put("available", true); put("reason", JSONObject.NULL); put("max_sessions", 1)
            put("permissions", JSONArray().put(JSONObject().put("name", "media_projection").put("state", if (privileged) "not_required" else "granted"))
                .put(JSONObject().put("name", "record_audio").put("state", if (audio) "granted" else "required"))
                .put(JSONObject().put("name", "root").put("state", if (inputKind == HostInputKind.ROOT) "granted" else "not_required"))
                .put(JSONObject().put("name", "shizuku").put("state", if (inputKind == HostInputKind.SHIZUKU) "granted" else "not_required"))
                .put(JSONObject().put("name", "accessibility").put("state", if (inputKind == HostInputKind.ACCESSIBILITY) "granted" else "not_required")))
            put("codecs", EncoderSelection.envelopes(codec, metrics.widthPixels, metrics.heightPixels, sourceRefreshRate))
            put("input", inputKind.capabilities(input))
            put("audio", JSONObject().put("playback", false).put("system_capture", audio).put("modes", JSONArray().put("muted").apply { if (audio) put("stereo") })
                .put("sample_rates", JSONArray().apply { if (audio) put(48000) }))
            put("displays", JSONArray().put(JSONObject().put("display_id", "android-default").put("name", "Android Screen")
                .put("x", 0).put("y", 0).put("width", metrics.widthPixels).put("height", metrics.heightPixels)
                .put("rotation_degrees", rotation * 90).put("scale_milli", (metrics.density * 1000).toInt()).put("virtual_display", false).put("input_mappable", inputMappable)))
        }.toString()
    }
}
