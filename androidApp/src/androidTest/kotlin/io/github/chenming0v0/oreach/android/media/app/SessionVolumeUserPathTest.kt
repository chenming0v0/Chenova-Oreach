// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import io.github.chenming0v0.oreach.domain.MediaTarget
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 双端云端场景：使用既有真实注册/批准流程，验证 MediaBindings 与 AndroidMediaPort 的整条音量链。 */
class SessionVolumeUserPathTest {
    @Test fun realClientSessionVolume() {
        CloudMediaUi(formal = true).use { ui ->
            val attempt = requireNotNull(ui.args.getString("attempt"))
            val audioExpected = requireNotNull(ui.args.getString("audio")).toBooleanStrict()
            val samples = JSONArray()
            val evidence = JSONObject().put("attempt", attempt).put("audio_expected", audioExpected)
            try {
                ui.open()
                ui.connect(false, requireNotNull(ui.args.getString("mediaPeerKey")), requireNotNull(ui.args.getString("mediaTarget")))
                ui.await("音量场景实际首帧", 90_000) { ui.app.media.state.value.phase == "streaming" && ui.app.media.state.value.presented > 0 }
                val current = ui.app.media.state.value
                val auth = requireNotNull(current.authorization)
                val target = MediaTarget(current.mediaId.toULong(), current.generation.toULong())
                evidence.put("session_id", auth.sessionId).put("media_id", target.mediaId.toString()).put("generation", target.generation.toString())
                if (audioExpected) {
                    ui.await("当前客户端实际音量能力", 15_000) { ui.app.mediaPort.state.value.volumeAvailable }
                    assertEquals(100, ui.app.mediaPort.state.value.volume)
                    if (ui.args.getString("viewOnly") == "true") {
                        check(!current.input.absoluteMouse && !current.input.relativeMouse && !current.input.text && !current.input.touch)
                    }
                    for (percent in listOf(0, 43, 100)) {
                        val before = ui.app.media.state.value.audioPlayed
                        runBlocking { ui.app.mediaPort.setVolume(target, percent) }
                        assertEquals(percent, ui.app.mediaPort.state.value.volume)
                        assertTrue(ui.app.mediaPort.state.value.volumeAvailable)
                        ui.await("调整音量后真实音频继续播放", 10_000) { ui.app.media.state.value.audioPlayed > before }
                        samples.put(JSONObject().put("requested", percent).put("confirmed", ui.app.mediaPort.state.value.volume)
                            .put("played_after", ui.app.media.state.value.audioPlayed))
                    }
                    assertTrue(runBlocking { runCatching { ui.app.mediaPort.setVolume(target.copy(generation = target.generation + 1uL), 1) }.isFailure })
                    assertEquals(100, ui.app.mediaPort.state.value.volume)
                } else {
                    assertFalse(ui.app.mediaPort.state.value.volumeAvailable)
                    assertTrue(runBlocking { runCatching { ui.app.mediaPort.setVolume(target, 50) }.isFailure })
                }
                runBlocking { ui.app.mediaPort.release(auth) }
                assertFalse(ui.app.mediaPort.state.value.volumeAvailable)
                assertEquals(100, ui.app.mediaPort.state.value.volume)
                assertTrue(runBlocking { runCatching { ui.app.mediaPort.setVolume(target, 50) }.isFailure })
                evidence.put("stopped", true).put("stale_target_rejected", true)
            } finally {
                evidence.put("samples", samples)
                File(ui.evidence, "session-volume-user-path-$attempt.json").writeText(evidence.toString(2))
                runBlocking { ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) } }
            }
        }
    }
}
