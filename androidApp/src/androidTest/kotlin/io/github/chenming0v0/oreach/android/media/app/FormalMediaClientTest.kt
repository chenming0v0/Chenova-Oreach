// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.os.SystemClock
import android.view.MotionEvent
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

/** 正式根独立入口，两轮均由 runner 启动本测试；成功前不以清理代替 UI 停止。 */
class FormalMediaClientTest {
    @Test fun realPhoneAppClient() {
        CloudMediaUi(formal = true).use { ui ->
            val attempt = requireNotNull(ui.args.getString("attempt"))
            val evidence = JSONObject().put("attempt", attempt)
            fun save() {
                evidence.put("ui", ui.formalUi.snapshot())
                File(ui.evidence, "formal-client-$attempt.json").writeText(evidence.toString(2))
            }
            try {
                ui.open()
                ui.connect(false, requireNotNull(ui.args.getString("mediaPeerKey")), requireNotNull(ui.args.getString("mediaTarget")))
                ui.await("正式根实际首帧", 90_000) { ui.app.media.state.value.phase == "streaming" && ui.app.media.state.value.presented > 0 }
                evidence.put("context", FormalMediaEvidence.context(ui)).put("first_frame", ui.app.media.state.value.presented)
                ui.formalUi.finishRemoteGuide()
                var fixture: JSONObject? = null
                ui.await("正式 host 夹具", 30_000) {
                    fixture = runCatching { JSONObject(File(ui.directory, "fixture.json").readText()) }.getOrNull()
                    fixture?.optString("attempt") == attempt
                }
                val definition = requireNotNull(fixture)
                lateinit var view: AndroidMediaView
                ui.scenario!!.onActivity { view = requireNotNull(RenderedMarker.media(it.window.decorView)) }
                val surfaceId = FormalMediaEvidence.surface(ui)
                check(surfaceId > 0 && ui.app.media.objects.contains(surfaceId))
                evidence.put("surface_id", surfaceId)
                val panel = FormalSurfaceProbe.verify(ui, view, definition, attempt)
                evidence.put("panel", panel); save()
                // 文本从正式 IME 面板发送；按钮从实际 AndroidMediaView 触摸入口进入网络。
                ui.formalUi.sendText(definition.getString("expected_text"))
                ui.await("收起键盘后原生输入恢复", 10_000) { FormalMediaEvidence.inputFlag(ui, view, "connected") }
                val downTime = SystemClock.uptimeMillis()
                touch(ui, view, definition.getJSONArray("button"), MotionEvent.ACTION_DOWN, downTime)
                SystemClock.sleep(100)
                touch(ui, view, definition.getJSONArray("button"), MotionEvent.ACTION_UP, downTime)
                val result = sample(ui, view, definition, attempt)
                evidence.put("stream", result); save()
                File(ui.directory, "client-observation.json").writeText(result.toString())
                var command: JSONObject? = null
                ui.await("正式 UI 停止命令", 45_000) {
                    command = runCatching { JSONObject(File(ui.directory, "peer-command.json").readText()) }.getOrNull()
                    command?.optString("attempt") == attempt && command?.optString("command") == "formal_stop"
                }
                ui.formalUi.tap("操作", "stop_panel_opened")
                ui.formalUi.tap("退出远控", "stop_clicked")
                ui.await("正式停止并回收 Surface", 30_000) {
                    ui.app.media.state.value.phase == "closed" && ui.app.media.state.value.authorization == null &&
                        !ui.app.media.objects.contains(surfaceId)
                }
                ui.await("正式远控根退出", 10_000) {
                    var absent = false
                    ui.scenario!!.onActivity { absent = RenderedMarker.media(it.window.decorView) == null }
                    absent
                }
                val stopped = JSONObject().put("attempt", attempt).put("id", requireNotNull(command).getString("id"))
                    .put("ui_stop", true).put("surface_removed", !ui.app.media.objects.contains(surfaceId))
                    .put("authorization_released", ui.app.media.state.value.authorization == null).put("root_exited", true)
                evidence.put("stop", stopped); save()
                File(ui.directory, "peer-observation.json").writeText(stopped.toString())
            } finally {
                save(); ui.saveState()
                ui.device.takeScreenshot(File(ui.evidence, "formal-client-$attempt.png"))
                ui.device.dumpWindowHierarchy(File(ui.evidence, "formal-client-$attempt.xml"))
                kotlinx.coroutines.runBlocking { ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) } }
            }
        }
    }
    private fun sample(ui: CloudMediaUi, view: AndroidMediaView, definition: JSONObject, attempt: String): JSONObject {
        val samples = JSONArray(); val start = SystemClock.elapsedRealtime()
        var last: RenderedMarker.Value? = null
        while (samples.length() < 3 || samples.getJSONObject(samples.length() - 1).getLong("monotonic_ms") -
            samples.getJSONObject(0).getLong("monotonic_ms") < 30_000) {
            check(SystemClock.elapsedRealtime() - start < 45_000) { "正式视频采样不足30秒" }
            val bitmap = RenderedMarker.copy(view)
            try {
                val value = RenderedMarker.decode(bitmap, definition.getJSONArray("marker"))
                check(value.nonce == definition.getString("nonce"))
                last?.let { check(value.frame > it.frame) { "正式根返回帧未递增" } }
                val name = "formal-$attempt-${samples.length()}.png"
                File(ui.evidence, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                samples.put(JSONObject().put("source", "client_rendered_pixels").put("nonce", value.nonce)
                    .put("frame_index", value.frame).put("monotonic_ms", SystemClock.elapsedRealtime()).put("screenshot", name))
                last = value
            } finally { bitmap.recycle() }
            SystemClock.sleep(1000)
        }
        val value = requireNotNull(last)
        check(value.clicks > 0 && value.textHash == definition.getString("expected_text").hashCode()) { "正式 UI 输入未出现在返回视频" }
        val state = ui.app.media.state.value
        check(state.presented >= 60)
        if (definition.getBoolean("audio")) check(state.audioPlayed >= 48_000)
        return JSONObject().put("attempt", attempt).put("nonce", value.nonce).put("source", "client_rendered_pixels")
            .put("decode_source", "moonlight_common_c").put("samples", samples).put("clicks", value.clicks)
            .put("text_hash", value.textHash).put("presented", state.presented)
            .put("statistics", JSONObject(state.snapshot).getJSONObject("statistics"))
    }
    companion object {
        internal fun touch(ui: CloudMediaUi, view: AndroidMediaView, rect: JSONArray, action: Int, downTime: Long = SystemClock.uptimeMillis()) {
            ui.scenario!!.onActivity {
                val x = view.surfaceView.left + (rect.getDouble(0) + rect.getDouble(2) / 2) * view.surfaceView.width
                val y = view.surfaceView.top + (rect.getDouble(1) + rect.getDouble(3) / 2) * view.surfaceView.height
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(downTime, now, action, x.toFloat(), y.toFloat(), 0)
                try { check(view.dispatchTouchEvent(event)) { "正式画面拒绝触摸" } } finally { event.recycle() }
            }
        }
    }
}
