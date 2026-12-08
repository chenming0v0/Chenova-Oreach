// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.content.Intent
import android.os.SystemClock
import android.util.AtomicFile
import androidx.test.core.app.ActivityScenario
import io.github.chenming0v0.oreach.android.media.CloudMediaFixtureActivity
import io.github.chenming0v0.oreach.android.media.RegistryNative
import io.github.chenming0v0.oreach.android.media.host.ProjectionService
import io.github.chenming0v0.oreach.domain.MediaTarget
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 双端云端场景：正式注册、批准和真实播放；专用收尾证据不依赖旧像素夹具。 */
class SessionVolumeUserPathTest {
    @Test fun realHostSessionVolume() {
        CloudMediaUi(formal = true).use { ui ->
            val evidence = metadata(ui)
            val attempt = evidence.getString("attempt")
            val audio = evidence.getBoolean("audio_expected")
            val viewOnly = evidence.getBoolean("view_only")
            var fixture: ActivityScenario<CloudMediaFixtureActivity>? = null
            try {
                ui.open()
                ui.connect(true, requireNotNull(ui.args.getString("mediaPeerKey")), ready = {
                    val identity = runBlocking { JSONObject(ui.app.native.request("info", "{}")) }
                    write(File(ui.directory, "request-ready.json"), metadata(ui)
                        .put("device_id", identity.getString("device_id")))
                })
                ui.await("音量场景真实录屏入口") { ui.app.media.state.value.phase == "awaiting_permission" }
                ui.projection(approve = true, requestAudio = audio, requestInput = !viewOnly)
                ui.await("音量场景真实采集准备", 30_000) {
                    val state = ui.app.media.state.value
                    state.captureId > 0 && state.snapshot.isNotEmpty() && !JSONObject(state.snapshot).isNull("route")
                }
                val old = ui.app.media.state.value
                val auth = requireNotNull(old.authorization)
                val authorizationId = requireNotNull(ui.app.media.authorizationForVerification())
                val bridge = requireNotNull(ui.app.media.captureForVerification())
                ui.await("API34 捕获尺寸回调", 10_000) {
                    val observed = JSONObject(bridge.capabilityObservation())
                    observed.getInt("resize_callbacks") > 0 && observed.getInt("capture_width") > 0 && observed.getInt("capture_height") > 0
                }
                val consent = JSONObject(bridge.capabilityObservation())
                check(consent.getBoolean("audio_capture") == audio)
                check(consent.getBoolean("audio_requested") == audio)
                check(consent.getBoolean("input_available") == !viewOnly)
                if (!viewOnly) check(consent.getBoolean("input_mappable") &&
                    consent.getInt("capture_width") == consent.getInt("display_width") &&
                    consent.getInt("capture_height") == consent.getInt("display_height"))
                check(!ui.app.mediaPort.state.value.volumeAvailable)
                evidence.put("context", FormalMediaEvidence.context(ui)).put("capture_id", old.captureId)
                    .put("snapshot_context", JSONObject(old.snapshot).getJSONObject("context")).put("consent", consent)
                if (audio) ui.instrumentation.context.assets.open("media/tone.wav").use { input ->
                    File(ui.directory, "tone.wav").outputStream().use { input.copyTo(it) }
                }
                fixture = ActivityScenario.launch(Intent(ui.context, CloudMediaFixtureActivity::class.java)
                    .putExtra("nonce", attempt).putExtra("audio", audio))
                ui.await("音量场景动态窗口与音源", 15_000) {
                    val definition = read(File(ui.directory, "fixture.json"))
                    definition?.optString("nonce") == attempt && (!audio || ui.app.media.state.value.audioCaptured >= 48_000)
                }
                val ready = metadata(ui).put("status", "ready").put("context", evidence.getJSONObject("context"))
                    .put("consent", consent).put("capture_id", old.captureId)
                    .put("audio_captured", ui.app.media.state.value.audioCaptured)
                    .put("audio_source", ui.app.media.state.value.audioSource)
                evidence.put("ready", ready)
                write(File(ui.directory, "volume-host-ready.json"), ready)
                var released: JSONObject? = null
                val releaseDeadline = SystemClock.elapsedRealtime() + 120_000
                // 对端正常 release 会关闭媒体；等待的是本轮 JUnit 成功后的收尾证据。
                while (SystemClock.elapsedRealtime() < releaseDeadline) {
                    released = read(File(ui.directory, "volume-client-released.json"))
                    if (released?.optString("attempt") == attempt) break
                    SystemClock.sleep(100)
                }
                check(released?.optString("attempt") == attempt) { "等待本轮客户端 release 证据超时" }
                val client = requireNotNull(released)
                sameRun(evidence, client)
                check(client.getString("status") == "passed" && client.getJSONObject("release").getBoolean("authorization_released"))
                check(client.getJSONObject("context").getString("session_id") == auth.sessionId)
                val hostContext = evidence.getJSONObject("context")
                for (key in hostContext.keys()) check(client.getJSONObject("host_context").get(key) == hostContext.get(key))
                evidence.put("client_release", client).put("audio_captured_after", ui.app.media.state.value.audioCaptured)
                // 只有客户端正常完成后才收尾本端；真实资源回收失败仍使测试失败。
                runBlocking { ui.app.mediaPort.release(auth); ui.app.sessions.request("disconnect", "{}") }
                ui.await("音量场景 host 关闭并撤销授权", 10_000) {
                    ui.app.media.state.value.phase == "closed" && ui.app.media.state.value.authorization == null
                }
                check(!ui.app.native.call { it.androidMediaIsAuthorized(authorizationId, old.mediaId.toULong(), old.generation.toULong(), it.platformToken()) })
                val captureRejected = runCatching { ui.app.native.call {
                    RegistryNative.unregister(it.platformToken().toLong(), old.captureId, true)
                } }.exceptionOrNull()?.message?.contains("-7") == true
                check(captureRejected)
                check(!bridge.input(old.mediaId, old.generation, 1, 0.5, 0.5, 0, 0, 0, 0, 0, 1.0, byteArrayOf()))
                val ports = JSONObject(old.snapshot).getJSONObject("route").getJSONObject("endpoint").getJSONObject("ports")
                for (name in listOf("http", "https", "rtsp")) java.net.ServerSocket().use {
                    it.reuseAddress = true; it.bind(java.net.InetSocketAddress("127.0.0.1", ports.getInt(name)))
                }
                for (name in listOf("video", "control", "audio")) java.net.DatagramSocket(null).use {
                    it.bind(java.net.InetSocketAddress("127.0.0.1", ports.getInt(name)))
                }
                ui.await("音量场景录屏前台服务退出", 5_000) {
                    @Suppress("DEPRECATION")
                    val running = ui.context.getSystemService(android.app.ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
                    running.none { it.service.className == ProjectionService::class.java.name }
                }
                fixture?.close(); fixture = null
                evidence.put("stop", JSONObject().put("client_release_seen", true).put("closed", true)
                    .put("authorization_released", true).put("old_capture_rejected", captureRejected)
                    .put("old_generation_input_rejected", true).put("ports_released", true).put("service_stopped", true))
                evidence.put("status", "passed")
            } finally {
                evidence.put("ui", ui.formalUi.snapshot())
                write(File(ui.evidence, "session-volume-host-$attempt.json"), evidence)
                try { runBlocking { ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) } } }
                finally { fixture?.close() }
            }
        }
    }

    @Test fun realClientSessionVolume() {
        CloudMediaUi(formal = true).use { ui ->
            val evidence = metadata(ui)
            val attempt = evidence.getString("attempt")
            val audioExpected = evidence.getBoolean("audio_expected")
            val viewOnly = evidence.getBoolean("view_only")
            val samples = JSONArray()
            try {
                ui.open()
                ui.connect(false, requireNotNull(ui.args.getString("mediaPeerKey")), requireNotNull(ui.args.getString("mediaTarget")))
                ui.await("音量场景实际首帧", 90_000) { ui.app.media.state.value.phase == "streaming" && ui.app.media.state.value.presented > 0 }
                val current = ui.app.media.state.value
                val auth = requireNotNull(current.authorization)
                val target = MediaTarget(current.mediaId.toULong(), current.generation.toULong())
                val authorizationId = requireNotNull(ui.app.media.authorizationForVerification())
                val surfaceId = FormalMediaEvidence.surface(ui)
                check(!current.host && target.generation == auth.generation && surfaceId > 0 && ui.app.media.objects.contains(surfaceId))
                check(ui.app.mediaBindings.clientPlaybackAuthorized(authorizationId, auth, target))
                evidence.put("context", FormalMediaEvidence.context(ui)).put("first_frame", current.presented)
                    .put("snapshot_context", JSONObject(current.snapshot).getJSONObject("context"))
                    .put("surface_id", surfaceId).put("rust_client_authorized", true)
                val offer = JSONObject(ui.app.mediaBindings.offer())
                check(offer.getString("session_id") == auth.sessionId && offer.getString("generation").toULong() == auth.generation)
                val modes = offer.getJSONObject("audio").getJSONArray("modes")
                check((0 until modes.length()).any { modes.getString(it) == "stereo" } == audioExpected)
                val input = offer.getJSONObject("input")
                val inputKeys = listOf("absolute_mouse", "relative_mouse", "mouse_buttons", "scroll", "raw_keyboard", "text", "touch", "global_back", "global_home")
                check(inputKeys.any { input.getBoolean(it) } == !viewOnly)
                check((current.input.absoluteMouse || current.input.relativeMouse || current.input.text || current.input.touch) == !viewOnly)
                evidence.put("offer", JSONObject().put("session_id", offer.getString("session_id"))
                    .put("generation", offer.getString("generation")).put("media_id", offer.getString("media_id"))
                    .put("audio", offer.getJSONObject("audio")).put("input", input))
                var ready: JSONObject? = null
                ui.await("本轮 host 真实音源就绪", 30_000) {
                    ready = read(File(ui.directory, "volume-host-ready.json"))
                    ready?.optString("attempt") == attempt
                }
                val host = requireNotNull(ready)
                sameRun(evidence, host)
                check(host.getString("status") == "ready" && host.getJSONObject("context").getString("session_id") == auth.sessionId)
                evidence.put("host_context", host.getJSONObject("context"))
                if (audioExpected) ui.await("当前客户端实际音量能力", 15_000) { ui.app.mediaPort.state.value.volumeAvailable }
                assertEquals(100, ui.app.mediaPort.state.value.volume)
                evidence.put("default_volume", ui.app.mediaPort.state.value.volume)
                val initialPlayed = ui.app.media.state.value.audioPlayed
                if (audioExpected) {
                    for (percent in listOf(0, 43, 100)) {
                        val before = ui.app.media.state.value.audioPlayed
                        val started = SystemClock.elapsedRealtime()
                        runBlocking { ui.app.mediaPort.setVolume(target, percent) }
                        assertEquals(percent, ui.app.mediaPort.state.value.volume)
                        assertTrue(ui.app.mediaPort.state.value.volumeAvailable)
                        ui.await("调整音量后真实音频继续播放", 10_000) {
                            SystemClock.elapsedRealtime() - started >= 1_000 && ui.app.media.state.value.audioPlayed > before
                        }
                        check(ui.app.media.state.value.authorization == auth && ui.app.media.state.value.mediaId == current.mediaId &&
                            ui.app.media.state.value.generation == current.generation && FormalMediaEvidence.surface(ui) == surfaceId)
                        samples.put(JSONObject().put("requested", percent).put("confirmed", ui.app.mediaPort.state.value.volume)
                            .put("played_before", before).put("played_after", ui.app.media.state.value.audioPlayed)
                            .put("started_ms", started).put("finished_ms", SystemClock.elapsedRealtime())
                            .put("volume_available", ui.app.mediaPort.state.value.volumeAvailable).put("context", FormalMediaEvidence.context(ui)))
                    }
                } else {
                    assertFalse(ui.app.mediaPort.state.value.volumeAvailable)
                    assertTrue(runBlocking { runCatching { ui.app.mediaPort.setVolume(target, 50) }.isFailure })
                    val started = SystemClock.elapsedRealtime()
                    ui.await("无音频场景继续呈现", 10_000) {
                        SystemClock.elapsedRealtime() - started >= 1_000 && ui.app.media.state.value.presented > current.presented
                    }
                    assertFalse(ui.app.mediaPort.state.value.volumeAvailable)
                    assertEquals(0L, ui.app.media.state.value.audioPlayed)
                    evidence.put("unavailable_rejected", true)
                }
                val wrongMedia = target.copy(mediaId = target.mediaId + 1uL)
                val wrongGeneration = target.copy(generation = target.generation + 1uL)
                for (stale in listOf(wrongMedia, wrongGeneration)) {
                    check(!runCatching { ui.app.mediaBindings.clientPlaybackAuthorized(authorizationId, auth, stale) }.getOrDefault(false))
                    assertTrue(runBlocking { runCatching { ui.app.mediaPort.setVolume(stale, 1) }.isFailure })
                }
                assertEquals(100, ui.app.mediaPort.state.value.volume)
                evidence.put("stale_media_rejected", true).put("stale_generation_rejected", true)
                    .put("audio_played_before", initialPlayed).put("audio_played_after", ui.app.media.state.value.audioPlayed)
                    .put("presented_after", ui.app.media.state.value.presented)
                runBlocking { ui.app.mediaPort.release(auth) }
                assertFalse(ui.app.mediaPort.state.value.volumeAvailable)
                assertEquals(100, ui.app.mediaPort.state.value.volume)
                assertTrue(runBlocking { runCatching { ui.app.mediaPort.setVolume(target, 50) }.isFailure })
                check(ui.app.media.state.value.phase == "closed" && ui.app.media.state.value.authorization == null)
                check(!ui.app.media.objects.contains(surfaceId))
                check(!runCatching { ui.app.mediaBindings.clientPlaybackAuthorized(authorizationId, auth, target) }.getOrDefault(false))
                runBlocking { ui.app.sessions.request("disconnect", "{}") }
                evidence.put("release", JSONObject().put("authorization_released", true).put("surface_removed", true)
                    .put("closed", true).put("rust_client_revoked", true).put("volume_available", false)
                    .put("volume", 100).put("set_volume_rejected", true))
                evidence.put("status", "passed")
            } finally {
                evidence.put("samples", samples).put("ui", ui.formalUi.snapshot())
                write(File(ui.evidence, "session-volume-user-path-$attempt.json"), evidence)
                if (evidence.getString("status") == "passed") write(File(ui.directory, "volume-client-released.json"), evidence)
                runBlocking { ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) } }
            }
        }
    }

    private fun metadata(ui: CloudMediaUi): JSONObject {
        fun arg(name: String) = requireNotNull(ui.args.getString(name)) { "缺少音量双端参数 $name" }
        val audio = arg("audio").toBooleanStrict()
        val viewOnly = arg("viewOnly").toBooleanStrict()
        val case = arg("volumeCase")
        val expected = when (case) {
            "realSessionVolumeControl" -> true to false
            "realSessionVolumeViewOnly" -> true to true
            "realSessionVolumeNoAudio" -> false to false
            else -> error("未知音量场景 $case")
        }
        check(expected == (audio to viewOnly))
        java.util.UUID.fromString(arg("attempt"))
        return JSONObject().put("schema_version", 1).put("case", case).put("attempt", arg("attempt"))
            .put("audio_expected", audio).put("view_only", viewOnly).put("status", "running")
            .put("binding", JSONObject().put("source_sha", arg("sourceSha")).put("run_id", arg("runId"))
                .put("run_attempt", arg("runAttempt")).put("app_apk_sha256", arg("appApkSha256"))
                .put("test_apk_sha256", arg("testApkSha256")))
    }
    private fun sameRun(expected: JSONObject, actual: JSONObject) {
        for (key in listOf("case", "attempt", "audio_expected", "view_only")) check(expected.get(key) == actual.get(key))
        val binding = expected.getJSONObject("binding")
        for (key in binding.keys()) check(binding.getString(key) == actual.getJSONObject("binding").getString(key))
    }
    private fun read(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()
    private fun write(file: File, value: JSONObject) {
        val target = AtomicFile(file)
        val stream = target.startWrite()
        try { stream.write(value.toString(2).toByteArray()); target.finishWrite(stream) }
        catch (failure: Throwable) { target.failWrite(stream); throw failure }
    }
}
