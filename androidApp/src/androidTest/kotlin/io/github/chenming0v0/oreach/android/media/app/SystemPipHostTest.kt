// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import io.github.chenming0v0.oreach.android.media.CloudMediaFixtureActivity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import java.io.File

/** 云端双端的真实录屏和输入接收端，与 SystemPipUserPathTest 同轮执行。 */
@SdkSuppress(minSdkVersion = 34)
class SystemPipHostTest {
    @Test fun realHostForSystemPip() {
        CloudMediaUi(formal = true).use { ui ->
            val evidence = SystemPipEvidence.metadata(ui)
            val attempt = evidence.getString("attempt")
            var fixture: ActivityScenario<CloudMediaFixtureActivity>? = null
            try {
                ui.open()
                ui.connect(true, requireNotNull(ui.args.getString("mediaPeerKey")), ready = {
                    val identity = runBlocking { JSONObject(ui.app.native.request("info", "{}")) }
                    SystemPipEvidence.write(File(ui.directory, "request-ready.json"), SystemPipEvidence.metadata(ui)
                        .put("device_id", identity.getString("device_id")))
                })
                ui.await("PiP 被控端真实录屏授权入口") { ui.app.media.state.value.phase == "awaiting_permission" }
                ui.projection(approve = true, requestAudio = true, requestInput = true)
                ui.await("PiP 被控端实际采集", 30_000) { ui.app.media.state.value.captureId > 0 }
                val auth = requireNotNull(ui.app.media.state.value.authorization)
                val captureId = ui.app.media.state.value.captureId
                check(ui.app.mediaPort.pipAuthorization.value == null)
                ui.instrumentation.context.assets.open("media/tone.wav").use { input ->
                    File(ui.directory, "tone.wav").outputStream().use { input.copyTo(it) }
                }
                fixture = ActivityScenario.launch(Intent(ui.context, CloudMediaFixtureActivity::class.java)
                    .putExtra("nonce", attempt).putExtra("audio", true))
                ui.await("PiP 本轮动态画面与音源", 15_000) {
                    SystemPipEvidence.read(File(ui.directory, "fixture.json"))?.optString("nonce") == attempt &&
                        ui.app.media.state.value.audioCaptured >= 48_000
                }
                val definition = requireNotNull(SystemPipEvidence.read(File(ui.directory, "fixture.json")))
                SystemPipEvidence.write(File(ui.directory, "fixture.json"), definition.put("attempt", attempt))
                evidence.put("context", FormalMediaEvidence.context(ui)).put("capture_id", captureId)
                    .put("audio_captured", ui.app.media.state.value.audioCaptured)
                SystemPipEvidence.write(File(ui.directory, "pip-host-ready.json"), SystemPipEvidence.metadata(ui)
                    .put("context", evidence.getJSONObject("context")).put("status", "ready"))
                var released: JSONObject? = null
                val deadline = SystemClock.elapsedRealtime() + 240_000
                while (SystemClock.elapsedRealtime() < deadline) {
                    if (ui.app.media.state.value.authorization == auth && ui.app.media.state.value.phase == "host_active" &&
                        ui.app.media.captureForVerification() != null) FormalMediaEvidence.pollHost(ui, attempt)
                    released = SystemPipEvidence.read(File(ui.directory, "pip-client-released.json"))
                    if (released?.optString("attempt") == attempt) break
                    SystemClock.sleep(100)
                }
                val client = requireNotNull(released) { "没有收到客户端实际关闭小窗后的回收证据" }
                SystemPipEvidence.sameRun(evidence, client)
                check(client.getString("status") == "passed" && client.getJSONObject("release").getBoolean("surface_removed"))
                check(client.getJSONObject("context").getString("session_id") == auth.sessionId)
                runBlocking { ui.app.mediaPort.release(auth); ui.app.sessions.request("disconnect", "{}") }
                check(!ui.app.media.objects.contains(captureId))
                check(ui.app.media.state.value.authorization == null && ui.app.media.state.value.phase == "closed")
                evidence.put("client", client).put("host_capture_released", true).put("status", "passed")
            } finally {
                SystemPipEvidence.write(File(ui.evidence, "system-pip-host-$attempt.json"), evidence)
                try { runBlocking { ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) } } }
                finally { fixture?.close() }
            }
        }
    }
}
