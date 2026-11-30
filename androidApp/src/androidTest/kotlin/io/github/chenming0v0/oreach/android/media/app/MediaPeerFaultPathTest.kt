// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.graphics.Color
import android.os.SystemClock
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

class MediaPeerFaultPathTest {
    @Test fun realPeer() {
        CloudMediaUi().use { ui ->
            val attempt = ui.args.getString("attempt") ?: error("缺少 attempt")
            ui.open()
            ui.connect(false, ui.args.getString("mediaPeerKey") ?: error("缺少对端身份"),
                ui.args.getString("mediaTarget") ?: error("缺少真实被控设备"))
            val end = SystemClock.elapsedRealtime() + 120_000
            var handled = ""
            try {
                while (SystemClock.elapsedRealtime() < end) {
                    if (ui.app.media.state.value.phase == "closed") {
                        if (ui.args.getString("expectNoMedia") == "true") check(ui.app.media.state.value.presented == 0L)
                        return
                    }
                    val command = runCatching { JSONObject(File(ui.directory, "peer-command.json").readText()) }.getOrNull()
                    if (command != null && command.optString("attempt") == attempt && command.getString("id") != handled &&
                        ui.app.media.state.value.phase == "streaming") {
                        lateinit var view: AndroidMediaView
                        ui.scenario!!.onActivity { view = requireNotNull(RenderedMarker.media(it.window.decorView)) }
                        val reply = JSONObject().put("attempt", attempt).put("id", command.getString("id"))
                        when (command.getString("command")) {
                            "input_after_rotation" -> {
                                val details = command.getJSONObject("details")
                                val fixture = JSONObject(File(ui.directory, "fixture.json").readText())
                                val nonce = details.getString("nonce")
                                check(fixture.getString("attempt") == attempt && fixture.getString("nonce") == nonce)
                                val rect = fixture.getJSONArray("button")
                                ui.scenario!!.onActivity {
                                    val x = view.surfaceView.left +
                                        (rect.getDouble(0) + rect.getDouble(2) / 2) * view.surfaceView.width
                                    val y = view.surfaceView.top +
                                        (rect.getDouble(1) + rect.getDouble(3) / 2) * view.surfaceView.height
                                    val time = SystemClock.uptimeMillis()
                                    for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                                        val event = android.view.MotionEvent.obtain(time,
                                            time + if (action == android.view.MotionEvent.ACTION_UP) 100 else 0,
                                            action, x.toFloat(), y.toFloat(), 0)
                                        try { check(view.dispatchTouchEvent(event)) } finally { event.recycle() }
                                    }
                                }
                                val baseline = details.getLong("baseline_clicks")
                                var pixels: RenderedMarker.Value? = null
                                ui.await("旋转后的远端点击出现在真实视频像素", 15_000) {
                                    val bitmap = runCatching { RenderedMarker.copy(view) }.getOrNull() ?: return@await false
                                    try {
                                        val value = runCatching { RenderedMarker.decode(bitmap, fixture.getJSONArray("marker")) }.getOrNull()
                                        if (value?.nonce == nonce && value.clicks > baseline) { pixels = value; true } else false
                                    } finally { bitmap.recycle() }
                                }
                                reply.put("nonce", nonce).put("clicks", requireNotNull(pixels).clicks)
                            }
                            "input_after_accessibility_revoked" -> {
                                ui.scenario!!.onActivity {
                                    view.requestFocus()
                                    check(view.input.text("revoked-$attempt"))
                                }
                                reply.put("submitted", true)
                            }
                            "protected_before", "protected_after" -> {
                                val fixture = JSONObject(File(ui.directory, "fixture.json").readText())
                                check(fixture.getString("attempt") == attempt)
                                val bitmap = RenderedMarker.copy(view)
                                try {
                                    val rect = fixture.getJSONArray("marker")
                                    if (command.getString("command") == "protected_before") {
                                        check(RenderedMarker.decode(bitmap, rect).nonce == fixture.getString("nonce"))
                                        reply.put("baseline_seen", true)
                                    } else {
                                        var black = 0
                                        for (y in 0 until 16) for (x in 0 until 16) {
                                            val color = bitmap.getPixel(((rect.getDouble(0) + (x + 0.5) / 16 * rect.getDouble(2)) * bitmap.width).toInt(),
                                                ((rect.getDouble(1) + (y + 0.5) / 16 * rect.getDouble(3)) * bitmap.height).toInt())
                                            if (Color.red(color) < 24 && Color.green(color) < 24 && Color.blue(color) < 24) black++
                                        }
                                        reply.put("black_cells", black).put("protected_observed", black >= 250)
                                    }
                                    File(ui.evidence, "${command.getString("command")}.png").outputStream().use {
                                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                                    }
                                } finally { bitmap.recycle() }
                            }
                            else -> error("未知的云端夹具命令")
                        }
                        handled = command.getString("id")
                        File(ui.directory, "peer-observation.json").writeText(reply.toString())
                    }
                    SystemClock.sleep(100)
                }
                error("另一端未完成停止")
            } finally { kotlinx.coroutines.runBlocking { ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) } } }
        }
    }
}
