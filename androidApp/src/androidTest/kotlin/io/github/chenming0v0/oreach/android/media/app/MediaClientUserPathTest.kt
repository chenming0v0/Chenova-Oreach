// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

/** 真正 GameStream → Surface → PixelCopy → 画面标记；文件只交换夹具坐标和观察证据。 */
class MediaClientUserPathTest {
    @Test fun identity() {
        CloudMediaUi().use { ui ->
            kotlinx.coroutines.runBlocking {
                File(ui.directory, "identity.json").writeText(ui.app.native.request("info", "{}"))
            }
        }
    }
    @Test fun realClientUserPath() {
        CloudMediaUi().use { ui ->
            try {
                val args = InstrumentationRegistry.getArguments()
                val target = args.getString("mediaTarget") ?: error("缺少真实被控设备 mediaTarget")
                val peer = args.getString("mediaPeerKey") ?: error("缺少已核对公钥 mediaPeerKey")
                val attempt = args.getString("attempt") ?: error("缺少跨设备 attempt")
                ui.open(); ui.connect(false, peer, target)
                ui.await("实际首帧", 90_000) { ui.app.media.state.value.phase == "streaming" && ui.app.media.state.value.presented > 0 }
                var fixture: JSONObject? = null
                ui.await("真实 host 夹具", 30_000) {
                    val file = File(ui.directory, "fixture.json")
                    fixture = runCatching { JSONObject(file.readText()) }.getOrNull()
                    fixture?.optString("attempt") == attempt
                }
                val definition = requireNotNull(fixture)
                val nonce = definition.getString("nonce")
                lateinit var view: AndroidMediaView
                ui.scenario!!.onActivity { view = requireNotNull(RenderedMarker.media(it.window.decorView)) }
                val samples = JSONArray(); val start = SystemClock.elapsedRealtime()
                var sent = false; var finalValue: RenderedMarker.Value? = null
                while (samples.length() < 2 || samples.getJSONObject(samples.length() - 1).getLong("monotonic_ms") -
                    samples.getJSONObject(0).getLong("monotonic_ms") < 30_000) {
                    check(SystemClock.elapsedRealtime() - start < 45_000) { "真实视频采样跨度不足" }
                    val bitmap = RenderedMarker.copy(view)
                    try {
                        val value = RenderedMarker.decode(bitmap, definition.getJSONArray("marker"))
                        check(value.nonce == nonce) { "返回视频 nonce 不匹配" }
                        val now = SystemClock.elapsedRealtime()
                        val name = "client-${samples.length()}.png"
                        File(ui.evidence, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        samples.put(JSONObject().put("source", "client_rendered_pixels").put("nonce", value.nonce)
                            .put("frame_index", value.frame).put("monotonic_ms", now).put("screenshot", name))
                        if (!sent && args.getString("viewOnly") != "true") {
                            ui.scenario!!.onActivity {
                                val rect = definition.getJSONArray("button")
                                val x = view.surfaceView.left + (rect.getDouble(0) + rect.getDouble(2) / 2) * view.surfaceView.width
                                val y = view.surfaceView.top + (rect.getDouble(1) + rect.getDouble(3) / 2) * view.surfaceView.height
                                val time = SystemClock.uptimeMillis()
                                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                                    val event = MotionEvent.obtain(time, time + if (action == MotionEvent.ACTION_UP) 100 else 0, action, x.toFloat(), y.toFloat(), 0)
                                    try { check(view.dispatchTouchEvent(event)) } finally { event.recycle() }
                                }
                                view.input.textMode = true
                                val editor = checkNotNull(view.onCreateInputConnection(android.view.inputmethod.EditorInfo())) {
                                    "正式输入法通道不可用"
                                }
                                check(editor.commitText(definition.getString("expected_text"), 1)) { "正式输入法未接受文本" }
                            }
                            sent = true
                        }
                        finalValue = value
                    } finally { bitmap.recycle() }
                    SystemClock.sleep(1000)
                }
                val last = requireNotNull(finalValue)
                if (args.getString("viewOnly") != "true") {
                    check(last.clicks > 0 && last.textHash == definition.getString("expected_text").hashCode()) { "输入结果未出现在真实返回视频中" }
                }
                val state = ui.app.media.state.value
                if (args.getString("viewOnly") == "true") {
                    check(!state.input.text && !state.input.absoluteMouse && !state.input.touch)
                    val rejected = kotlinx.coroutines.runBlocking { runCatching {
                        ui.app.native.request("media.input", JSONObject().put("schema_version", 1).put("media_id", state.mediaId)
                            .put("generation", state.generation).put("events", JSONArray().put(JSONObject()
                                .put("kind", "utf8_text").put("text", "view-only-probe"))).toString())
                    }.isFailure }
                    check(rejected) { "API34+ 仅观看时原生输入未被拒绝" }
                }
                check(state.presented >= 60)
                if (definition.getBoolean("audio")) check(state.audioPlayed >= 48_000) { "实际播放头未增长" }
                val result = JSONObject().put("attempt", attempt).put("nonce", nonce).put("source", "client_rendered_pixels")
                    .put("decode_source", "moonlight_common_c").put("samples", samples).put("clicks", last.clicks)
                    .put("text_hash", last.textHash).put("statistics", JSONObject(state.snapshot).getJSONObject("statistics"))
                File(ui.directory, "client-observation.json").writeText(result.toString())
                ui.await("被控端停止", 45_000) { ui.app.media.state.value.phase == "closed" }
            } finally { kotlinx.coroutines.runBlocking { ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) } } }
        }
    }
}
