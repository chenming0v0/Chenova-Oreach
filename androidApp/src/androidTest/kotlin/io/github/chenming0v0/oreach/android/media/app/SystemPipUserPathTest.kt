// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.uiautomator.By
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import io.github.chenming0v0.oreach.domain.MediaUiState
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 真正 MainActivity + 正式按钮 + SystemUI；账号、批准、帧和输入均来自另一台云端设备。 */
@SdkSuppress(minSdkVersion = 26)
class SystemPipUserPathTest {
    @Test fun realMainActivityPipRestoreAndDismiss() {
        CloudMediaUi(formal = true).use { ui ->
            val evidence = SystemPipEvidence.metadata(ui)
            val attempt = evidence.getString("attempt")
            val watch = evidence.getString("case") == "watch"
            var scenario: ActivityScenario<MainActivity>? = null
            val samples = JSONArray()
            try {
                ui.registration.begin()
                ui.prepareProfile()
                scenario = ActivityScenario.launch(Intent(ui.context, MainActivity::class.java))
                val active = requireNotNull(scenario)
                var activity: MainActivity? = null
                active.onActivity { activity = it }
                val originalActivity = requireNotNull(activity)
                check(originalActivity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE))
                ui.await("正式 MainActivity 真实注册", 30_000) {
                    runBlocking { JSONObject(ui.app.native.request("control_plane", """{"op":"status","profile_id":"media75"}""")).getBoolean("registered") }
                }
                SystemPipEvidence.awaitNetwork(ui, evidence)
                evidence.put("activity", originalActivity.javaClass.name)
                ui.formalUi.openAssist()
                ui.connect(false, requireNotNull(ui.args.getString("mediaPeerKey")), requireNotNull(ui.args.getString("mediaTarget")))
                ui.await("PiP 实际首帧", 90_000) { ui.app.media.state.value.phase == "streaming" && ui.app.media.state.value.presented > 0 }
                val before = ui.app.media.state.value
                val auth = requireNotNull(before.authorization)
                val nativeOwner = requireNotNull(ui.app.media.authorizationForVerification())
                val surfaceId = FormalMediaEvidence.surface(ui)
                var mediaView: AndroidMediaView? = null
                active.onActivity { mediaView = RenderedMarker.media(it.window.decorView) }
                val view = requireNotNull(mediaView)
                val surfaceView = view.surfaceView
                val surface = surfaceView.holder.surface
                val serial = FormalMediaEvidence.field(ui.app.media, "sessionSerial")
                ui.await("正式远控引导结束", 20_000) {
                    val next = ui.device.findObject(By.text("下一步")) ?: ui.device.findObject(By.text("知道了"))
                    if (next != null) { next.click(); SystemClock.sleep(200) }
                    FormalMediaEvidence.inputFlag(ui, view, "connected")
                }
                var host: JSONObject? = null
                var fixture: JSONObject? = null
                ui.await("PiP 同轮被控端实际画面", 30_000) {
                    host = SystemPipEvidence.read(File(ui.directory, "pip-host-ready.json"))
                    fixture = SystemPipEvidence.read(File(ui.directory, "fixture.json"))
                    host?.optString("attempt") == attempt && fixture?.optString("nonce") == attempt
                }
                SystemPipEvidence.sameRun(evidence, requireNotNull(host))
                val definition = requireNotNull(fixture)
                check(requireNotNull(host).getJSONObject("context").getString("session_id") == auth.sessionId)
                evidence.put("context", FormalMediaEvidence.context(ui)).put("surface_id", surfaceId)
                    .put("native_owner", nativeOwner.toString()).put("session_serial", serial)
                    .put("view_identity", System.identityHashCode(view)).put("surface_identity", System.identityHashCode(surface))
                fun verifySameOwner(stage: String) {
                    val previousFrame = ui.app.media.state.value.presented
                    ui.await("$stage 画面继续出帧", 10_000) { ui.app.media.state.value.presented > previousFrame }
                    ui.instrumentation.runOnMainSync {
                        check(!originalActivity.isDestroyed && !originalActivity.isFinishing)
                        check(RenderedMarker.media(originalActivity.window.decorView) === view)
                        check(view.surfaceView === surfaceView && surfaceView.holder.surface === surface && surface.isValid)
                    }
                    val now = ui.app.media.state.value
                    check(now.authorization == auth && now.mediaId == before.mediaId && now.generation == before.generation)
                    check(FormalMediaEvidence.surface(ui) == surfaceId && ui.app.media.objects.contains(surfaceId))
                    check(ui.app.media.authorizationForVerification() == nativeOwner)
                    check(FormalMediaEvidence.field(ui.app.media, "sessionSerial") == serial)
                    val bitmap = RenderedMarker.copy(view)
                    try {
                        val marker = RenderedMarker.decode(bitmap, definition.getJSONArray("marker"))
                        check(marker.nonce == attempt)
                        if (samples.length() > 0) check(marker.frame > samples.getJSONObject(samples.length() - 1).getLong("frame"))
                        samples.put(JSONObject().put("stage", stage).put("frame", marker.frame).put("presented", now.presented)
                            .put("nonce", marker.nonce).put("source", "client_rendered_pixels")
                            .put("context", FormalMediaEvidence.context(ui)).put("surface_id", FormalMediaEvidence.surface(ui))
                            .put("native_owner", ui.app.media.authorizationForVerification().toString())
                            .put("session_serial", FormalMediaEvidence.field(ui.app.media, "sessionSerial"))
                            .put("view_identity", System.identityHashCode(view)).put("surface_identity", System.identityHashCode(surface))
                            .put("same_activity", true).put("same_surface", true).put("same_native_owner", true))
                        File(ui.evidence, "pip-$stage-$attempt.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    } finally { bitmap.recycle() }
                }
                verifySameOwner("before")
                if (watch) {
                    ui.formalUi.tap("操作"); ui.formalUi.tap("仅观看")
                    ui.await("用户仅观看选择生效", 5_000) { !ui.app.mediaPort.state.value.inputEnabled }
                    ui.formalUi.tap("操作")
                }
                val inputBefore = ui.app.mediaPort.state.value.inputEnabled
                evidence.put("input_before", inputBefore)
                assertEquals(!watch, inputBefore)
                val target = io.github.chenming0v0.oreach.domain.MediaTarget(before.mediaId.toULong(), before.generation.toULong())
                ui.await("真实会话音量能力", 10_000) { ui.app.mediaPort.state.value.volumeAvailable }
                runBlocking { ui.app.mediaPort.setVolume(target, 43) }
                val volumeBefore = ui.app.mediaPort.state.value.volume
                assertEquals(43, volumeBefore)
                runBlocking { ui.app.mediaPort.setFullscreen(target, true) }
                assertTrue(ui.app.mediaPort.state.value.fullscreen)
                // 全屏入口只有显示工具条；恢复常规 chrome 后通过正式 PiP 按钮进入。
                runBlocking { ui.app.mediaPort.setFullscreen(target, false) }
                var savedAction: (() -> Unit)? = null
                ui.instrumentation.runOnMainSync {
                    val shared = FormalMediaEvidence.field(ui.app.mediaPort.pip, "shared") as MediaUiState
                    savedAction = requireNotNull(ui.app.mediaPort.pip.action(shared))
                    assertNull(ui.app.mediaPort.pip.action(shared.copy(target = target.copy(mediaId = target.mediaId + 1u))))
                    assertNull(ui.app.mediaPort.pip.action(shared.copy(target = target.copy(generation = target.generation + 1u))))
                }
                fun pressRemote() {
                    ui.device.waitForIdle()
                    ui.instrumentation.runOnMainSync {
                        val rect = definition.getJSONArray("button")
                        val x = view.surfaceView.left + (rect.getDouble(0) + rect.getDouble(2) / 2) * view.surfaceView.width
                        val y = view.surfaceView.top + (rect.getDouble(1) + rect.getDouble(3) / 2) * view.surfaceView.height
                        val now = SystemClock.uptimeMillis()
                        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
                        try { check(view.dispatchTouchEvent(down)) } finally { down.recycle() }
                    }
                }
                if (!watch) {
                    pressRemote()
                    evidence.put("input_down", FormalMediaEvidence.probe(ui, attempt, true))
                }
                ui.formalUi.tap("操作"); ui.formalUi.tap("小窗模式")
                ui.await("系统 PiP 实际进入回调", 15_000) {
                    ui.app.mediaPort.pip.state.value.active && originalActivity.isInPictureInPictureMode
                }
                assertFalse(ui.app.mediaPort.state.value.inputEnabled)
                assertFalse(FormalMediaEvidence.inputFlag(ui, view, "connected"))
                assertFalse(FormalMediaEvidence.inputFlag(ui, view, "held"))
                ui.instrumentation.runOnMainSync { assertFalse(view.hasPointerCapture()) }
                evidence.put("input_released", FormalMediaEvidence.probe(ui, attempt, false))
                    .put("pip_input_disabled", !ui.app.mediaPort.state.value.inputEnabled)
                    .put("mapper_released", !FormalMediaEvidence.inputFlag(ui, view, "held"))
                ui.instrumentation.runOnMainSync { evidence.put("pointer_capture_released", !view.hasPointerCapture()) }
                val inPipFrame = ui.app.media.state.value.presented
                ui.await("PiP 内实际画面继续呈现", 10_000) { ui.app.media.state.value.presented > inPipFrame + 3 }
                verifySameOwner("pip")
                assertFalse(ui.device.hasObject(By.text("操作")))
                SystemPipEvidence.systemButton(ui, expand = true)
                ui.await("系统 PiP 恢复回调和焦点", 15_000) {
                    !ui.app.mediaPort.pip.state.value.active && !originalActivity.isInPictureInPictureMode && originalActivity.hasWindowFocus()
                }
                ui.await("恢复原输入选择", 5_000) {
                    ui.app.mediaPort.state.value.inputEnabled == inputBefore &&
                        FormalMediaEvidence.inputFlag(ui, view, "connected") == inputBefore
                }
                assertEquals(volumeBefore, ui.app.mediaPort.state.value.volume)
                evidence.put("volume_before", volumeBefore).put("volume_restored", ui.app.mediaPort.state.value.volume)
                verifySameOwner("restored")
                // 屏幕尺寸配置变化必须保留相同 Activity/Surface；super 负责更新 Compose 配置资源。
                ui.device.setOrientationLeft()
                ui.await("旋转后继续出帧", 10_000) { ui.app.media.state.value.presented > inPipFrame + 10 }
                verifySameOwner("rotated")
                runBlocking { ui.app.mediaPort.setFullscreen(target, true) }
                if (!watch) {
                    pressRemote()
                    evidence.put("fullscreen_input_down", FormalMediaEvidence.probe(ui, attempt, true))
                }
                ui.instrumentation.runOnMainSync { savedAction!!.invoke() }
                ui.await("第二次系统 PiP 回调", 15_000) { ui.app.mediaPort.pip.state.value.active }
                assertTrue(ui.app.mediaPort.state.value.fullscreen)
                assertFalse(ui.app.mediaPort.state.value.inputEnabled)
                assertFalse(FormalMediaEvidence.inputFlag(ui, view, "connected"))
                assertFalse(FormalMediaEvidence.inputFlag(ui, view, "held"))
                ui.instrumentation.runOnMainSync { assertFalse(view.hasPointerCapture()) }
                evidence.put("fullscreen_input_released", FormalMediaEvidence.probe(ui, attempt, false))
                evidence.put("fullscreen_retained", ui.app.mediaPort.state.value.fullscreen)
                verifySameOwner("fullscreen-pip")
                SystemPipEvidence.systemButton(ui, expand = false)
                ui.await("关闭 PiP 后释放原生媒体与 Surface", 30_000) {
                    ui.app.media.state.value.authorization == null && ui.app.media.state.value.phase == "closed" &&
                        !ui.app.media.objects.contains(surfaceId)
                }
                assertNull(ui.app.mediaPort.pipAuthorization.value)
                assertFalse(ui.app.mediaPort.state.value.volumeAvailable)
                ui.instrumentation.runOnMainSync { savedAction!!.invoke() }
                assertFalse(ui.app.mediaPort.pip.state.value.active)
                assertFalse(runCatching { ui.app.mediaBindings.clientPlaybackAuthorized(nativeOwner, auth, target) }.getOrDefault(false))
                evidence.put("release", JSONObject().put("closed", true).put("surface_removed", true)
                    .put("rust_authorization_revoked", true).put("old_action_rejected", true))
                    .put("input_restored_to", inputBefore).put("system_callback_entered", true).put("system_callback_restored", true)
                    .put("status", "passed")
            } finally {
                evidence.put("samples", samples)
                SystemPipEvidence.write(File(ui.evidence, "system-pip-client-$attempt.json"), evidence)
                if (evidence.getString("status") == "passed") SystemPipEvidence.write(File(ui.directory, "pip-client-released.json"), evidence)
                try { runBlocking { ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) } } }
                finally { scenario?.close(); ui.device.unfreezeRotation() }
            }
        }
    }
}
