// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.media.app.*
import io.github.chenming0v0.oreach.android.media.client.AndroidMediaView
import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CurrentStreamConfigurationTest {
    private fun fixture(): Pair<StreamConfigurationOwner, StreamStartAttempt> {
        val owner = StreamConfigurationOwner()
        val attempt = owner.begin(MediaAuthorization("route", "profile", "session", "peer", "key", MediaRole.Client, 1u, Long.MAX_VALUE))
        check(owner.submitted(attempt.key, MediaTarget(7u, 1u)))
        check(owner.streaming(attempt.key, MediaTarget(7u, 1u)))
        return owner to attempt
    }
    private fun idle() = """{"schema_version":2,"session_id":"session","target":{"schema_version":1,"media_id":7,"generation":1},"request_id":null,"outcome":"idle","phase":"stable","stream_revision":1,"applied_revision":null,"from_stream_revision":null,"to_stream_revision":null,"requested":null,"capability":{"control_version":2,"route_epoch_version":2,"can_change_current":true,"reason":null},"current_stream_usable":true,"cleanup_pending":false,"remaining_ms":null,"observed":{"host":null,"decoder":null,"first_presented":null,"measured":null},"missing_evidence":[],"error":null}"""
    @Test fun realInitialOptionsBindToTheSameOwner(): Unit = runBlocking {
        val (owner, attempt) = fixture()
        val adapter = AndroidCurrentStreamConfiguration(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String = idle()
        }, enabled = true)
        assertSame(owner.streamConfiguration, adapter.controller.streamConfiguration)
        adapter.submitted(attempt, streamOptions(attempt.preference, true))
        owner.saveNextStart(owner.streamConfiguration.value.nextPreference.copy(bitrateKbps = 14000, qualityPreset = null))
        adapter.streaming(attempt, MediaTarget(7u, 1u))
        val attached = requireNotNull(owner.streamConfiguration.value.currentStream)
        assertEquals(8000u, attached.options!!.bitrateKbps)
        assertEquals("stereo", attached.options!!.audio)
        assertEquals(1uL, attached.streamRevision)
    }
    @Test fun stopWinsAgainstLateInitialStatus(): Unit = runBlocking {
        val (owner, attempt) = fixture()
        val entered = CompletableDeferred<Unit>(); val released = CompletableDeferred<Unit>()
        val adapter = AndroidCurrentStreamConfiguration(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String {
                entered.complete(Unit); released.await(); return idle()
            }
        }, enabled = true)
        adapter.submitted(attempt, streamOptions(attempt.preference, false))
        val reading = launch { adapter.streaming(attempt, MediaTarget(7u, 1u)) }
        entered.await(); adapter.retire(attempt); released.complete(Unit); reading.join()
        assertTrue(owner.streamConfiguration.value.currentStreamRetired)
        assertNull(owner.streamConfiguration.value.currentStream)
        assertNull(requireNotNull(adapter.controller.inputBarrier).capture(MediaTarget(7u, 1u)))
    }
    @Test fun foreignStatusCannotAttachCurrentStream(): Unit = runBlocking {
        val (owner, attempt) = fixture()
        val adapter = AndroidCurrentStreamConfiguration(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String = idle().replace("\"session\"", "\"foreign\"")
        }, enabled = true)
        adapter.submitted(attempt, streamOptions(attempt.preference, false)); adapter.streaming(attempt, MediaTarget(7u, 1u))
        assertNull(owner.streamConfiguration.value.currentStream)
    }
    @Test fun absentV2StatusKeepsInitialPlayback(): Unit = runBlocking {
        val (owner, attempt) = fixture()
        val adapter = AndroidCurrentStreamConfiguration(owner, object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String = error("unsupported")
        }, enabled = true)
        adapter.submitted(attempt, streamOptions(attempt.preference, false)); adapter.streaming(attempt, MediaTarget(7u, 1u))
        assertEquals(StreamConfigurationPhase.StreamingUnconfirmed, owner.streamConfiguration.value.phase)
        assertFalse(owner.streamConfiguration.value.currentStreamRetired)
        val barrier = requireNotNull(adapter.controller.inputBarrier)
        var sent = false
        assertTrue(barrier.send(requireNotNull(barrier.capture(MediaTarget(7u, 1u)))) { sent = true })
        assertTrue(sent)
        assertTrue(adapter.controller.changeCurrent(MediaTarget(7u, 1u), StreamPreference()) is StreamChangeResult.Unsupported)
    }
}

/** 同批准S1入口；缺实际参数必须失败，并保留全部原始状态。 */
class CurrentStreamClientSystemTest {
    @Test fun sameApprovalChangesTwice(): Unit = runBlocking { runClient("positive") }
    @Test fun projectionRevocationDuringChange(): Unit = runBlocking { runClient("projection_stop") }
    @Test fun stopDuringChangePhase(): Unit = runBlocking { runClient("phase_stop") }

    private suspend fun runClient(case: String) {
        CloudMediaUi().use { ui ->
            val attempt = requireNotNull(ui.args.getString("attempt"))
            val evidence = JSONObject().put("attempt", attempt).put("case", case).put("status", "running")
                .put("binding", StreamConfigurationEvidence.binding())
                .put("stream_fps", (ui.args.getString("streamFps") ?: "30").toInt())
            val statuses = JSONArray(); evidence.put("statuses", statuses)
            val raw = File(ui.evidence, "stream-change-client-$attempt.jsonl")
            raw.writeText("")
            fun save() {
                File(ui.evidence, "stream-change-client-$attempt.json").writeText(evidence.toString(2))
                File(ui.directory, "stream-change-client.json").writeText(evidence.toString())
            }
            try {
                val port = ui.app.mediaPort.streamConfigurationPort
                check(port.saveNextStart(port.streamConfiguration.value.nextPreference.copy(bitrateKbps = 8000, fps = 30, qualityPreset = null)) is StreamChangeResult.SavedForNextStart)
                ui.open(); ui.connect(false, requireNotNull(ui.args.getString("mediaPeerKey")), requireNotNull(ui.args.getString("mediaTarget")))
                ui.await("S1初始真实呈现与owner绑定", 90_000) {
                    ui.app.media.state.value.phase == "streaming" && ui.app.media.state.value.presented > 0 &&
                        port.streamConfiguration.value.currentStream?.options != null
                }
                val attached = requireNotNull(port.streamConfiguration.value.currentStream)
                val surface = FormalMediaEvidence.surface(ui)
                evidence.put("context", StreamConfigurationEvidence.context(ui.app)).put("surface_id", surface)
                    .put("initial_revision", attached.streamRevision.toString())
                val auth = requireNotNull(ui.app.media.state.value.authorization)
                val audio = ui.args.getString("audio") == "true"
                if (audio) ui.app.mediaPort.setVolume(attached.target, 43)
                evidence.put("volume", if (audio) 43 else JSONObject.NULL)
                var definition: JSONObject? = null
                ui.await("S1源画面夹具", 30_000) {
                    definition = runCatching { JSONObject(File(ui.directory, "fixture.json").readText()) }.getOrNull()
                    definition?.optString("attempt") == attempt
                }
                val fixture = requireNotNull(definition)
                lateinit var view: AndroidMediaView
                ui.scenario!!.onActivity { view = requireNotNull(RenderedMarker.media(it.window.decorView)) }
                val samples = JSONArray(); var last: RenderedMarker.Value? = null
                fun sample() {
                    val bitmap = RenderedMarker.copy(view)
                    try {
                        val value = RenderedMarker.decode(bitmap, fixture.getJSONArray("marker"))
                        check(value.nonce == fixture.getString("nonce")); last = value
                        samples.put(JSONObject().put("source", "client_rendered_pixels").put("nonce", value.nonce)
                            .put("frame_index", value.frame).put("monotonic_ms", SystemClock.elapsedRealtime()))
                    } finally { bitmap.recycle() }
                }
                val down = SystemClock.uptimeMillis()
                FormalMediaClientTest.touch(ui, view, fixture.getJSONArray("button"), MotionEvent.ACTION_DOWN, down)
                SystemClock.sleep(100)
                FormalMediaClientTest.touch(ui, view, fixture.getJSONArray("button"), MotionEvent.ACTION_UP, down)
                ui.scenario!!.onActivity { view.input.textMode = true; check(view.input.text(fixture.getString("expected_text"))) }
                sample()
                val warmup = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() - warmup < 30_000) { delay(1000); sample() }
                for (budget in if (case == "positive") listOf(14000, 8000) else listOf(14000)) {
                    val before = requireNotNull(port.streamConfiguration.value.currentStream)
                    val selected = port.streamConfiguration.value.nextPreference.copy(bitrateKbps = budget,
                        fps = (ui.args.getString("streamFps") ?: "30").toInt(), qualityPreset = null)
                    val completed = coroutineScope {
                        val previousRequest = port.streamConfiguration.value.currentChange?.key?.requestId
                        // 公共入口等待终态；并行观察才能在真实中间阶段停止，并保留失败原文。
                        val changing = async { port.changeCurrent(attached.target, selected) }
                        try {
                            withTimeout(10_000) {
                                while (true) {
                                    val observed = port.streamConfiguration.value.currentChange
                                    // owner先登记，首次真实回执到达后才可按request_id查询引擎。
                                    if (observed != null && observed.key.requestId != previousRequest && observed.status != null) break
                                    check(!changing.isCompleted) { "S1未提交实际交易：${changing.await()}" }
                                    delay(10)
                                }
                            }
                            val change = requireNotNull(port.streamConfiguration.value.currentChange)
                            check(change.key.fromStreamRevision == before.streamRevision)
                            val deadline = SystemClock.elapsedRealtime() + 65_000
                            var applied = false; var stopped = false
                            while (SystemClock.elapsedRealtime() < deadline) {
                                val reply = ui.app.native.request(CurrentStreamRequests.statusOperation,
                                    CurrentStreamRequests.status(change.key.attempt, change.key.target, change.key.requestId))
                                raw.appendText(reply + "\n")
                                val status = CurrentStreamStatus.parse(reply, change.submission)
                                statuses.put(JSONObject(reply)); save()
                                if (case == "phase_stop" && status.phase.wire == requireNotNull(ui.args.getString("stopPhase"))) {
                                    evidence.put("stop_phase", status.phase.wire)
                                    ui.app.mediaPort.interrupt(auth); ui.app.mediaPort.release(auth); stopped = true; break
                                }
                                if (status.outcome == CurrentStreamOutcome.Applied) {
                                    check(case == "positive" && status.strictApplied()); applied = true; break
                                }
                                if (status.outcome in setOf(CurrentStreamOutcome.Failed, CurrentStreamOutcome.Stopped)) {
                                    check(case == "projection_stop") { "严格流确认失败：${status.error}" }; stopped = true; break
                                }
                                check(status.outcome == CurrentStreamOutcome.Pending)
                                delay(10)
                            }
                            if (case == "positive") {
                                check(applied) { "流切换未在截止内完成严格Applied" }
                                val result = changing.await()
                                check(result is StreamChangeResult.Current && result.result is CurrentStreamChangeResult.Applied &&
                                    result.result.status.strictApplied()) { "公共controller未确认严格Applied：$result" }
                            } else check(stopped) { "未观察到要求的实际停止阶段" }
                            applied
                        } finally { changing.cancelAndJoin() }
                    }
                    if (!completed) break
                    check(FormalMediaEvidence.surface(ui) == surface && ui.app.media.objects.contains(surface))
                    check(ui.app.media.state.value.authorization == auth)
                    if (audio) ui.await("新sink恢复原会话音量", 5000) { ui.app.mediaPort.state.value.volume == 43 }
                    delay(1000); sample()
                }
                if (case == "positive") {
                    val value = requireNotNull(last)
                    check(value.clicks > 0 && value.textHash == fixture.getString("expected_text").hashCode())
                    val result = JSONObject().put("attempt", attempt).put("nonce", value.nonce).put("source", "client_rendered_pixels")
                        .put("decode_source", "moonlight_common_c").put("samples", samples).put("clicks", value.clicks).put("text_hash", value.textHash)
                    File(ui.directory, "client-observation.json").writeText(result.toString())
                    evidence.put("surface_after", FormalMediaEvidence.surface(ui)).put("context_after", StreamConfigurationEvidence.context(ui.app))
                        .put("statistics", JSONObject(ui.app.media.state.value.snapshot).getJSONObject("statistics"))
                        .put("samples", samples).put("volume_after", if (audio) ui.app.mediaPort.state.value.volume else JSONObject.NULL)
                } else {
                    File(ui.directory, "stream-change-stop.json").writeText(JSONObject().put("attempt", attempt).put("stopped", true).toString())
                }
                ui.await("S1最终完整回收", 30_000) { ui.app.media.state.value.phase == "closed" }
                check(!ui.app.media.objects.contains(surface))
                evidence.put("closed", true).put("surface_removed", true).put("status", "passed")
            } finally {
                save(); ui.saveState()
                ui.app.media.state.value.authorization?.let { ui.app.mediaPort.release(it) }
            }
        }
    }
}
