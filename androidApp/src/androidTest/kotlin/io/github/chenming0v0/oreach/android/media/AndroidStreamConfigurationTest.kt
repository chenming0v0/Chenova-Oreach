// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.media.app.FormalMediaClientTest
import io.github.chenming0v0.oreach.android.media.app.MediaClientUserPathTest
import io.github.chenming0v0.oreach.android.media.app.MediaPeerFaultPathTest
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.media.client.MoonlightCapabilities
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AndroidStreamConfigurationTest {
    private fun auth(generation: ULong = 1u) = MediaAuthorization("route", "profile", "session", "peer", "key", MediaRole.Client, generation, Long.MAX_VALUE)
    private fun localRow(codec: String, width: Int, height: Int, fps: Int, supported: Boolean) = JSONObject()
        .put("codec", codec).put("width", width).put("height", height).put("fps", fps)
        .put("implementation", "test-decoder").put("hardware", codec != "h264")
        .put("bit_depth", 8).put("hdr", false).put("supported", supported)
        .put("reason", if (supported) JSONObject.NULL else "设备不支持该模式")
    private fun local(fps: List<Int>, codec: String = "h264") = JSONArray().apply {
        StreamConfigurationPolicy.framesPerSecond.forEach { put(localRow(codec, 1280, 720, it, it in fps)) }
    }
    private fun offer(vararg modes: Triple<Int, Int, Int>) = offerCodec("h264", *modes)
    private fun offerCodec(codec: String, vararg modes: Triple<Int, Int, Int>) = JSONObject().put("session_id", "session").put("generation", "1")
        .put("codecs", JSONArray().apply { modes.forEach { (w, h, f) -> put(JSONObject().put("codec", codec)
            .put("max_width", w).put("max_height", h).put("max_fps", f).put("bit_depths", JSONArray().put(8))
            .put("hdr", false).put("hardware", codec != "h264").put("implementation", "test-host")) } })

    @Test fun defaultOptionsKeepV1FieldsAndUnits() {
        val value = JSONObject(streamOptions(StreamPreference(), false))
        assertEquals(setOf("width", "height", "fps", "bitrate_kbps", "codec", "bit_depth", "hdr", "audio", "packet_size"), value.keys().asSequence().toSet())
        assertEquals(1280, value.getInt("width")); assertEquals(720, value.getInt("height"))
        assertEquals(30, value.getInt("fps")); assertEquals(8000, value.getInt("bitrate_kbps"))
        assertEquals("h264", value.getString("codec")); assertEquals(8, value.getInt("bit_depth"))
        assertFalse(value.getBoolean("hdr")); assertEquals("muted", value.getString("audio")); assertEquals(1024, value.getInt("packet_size"))
    }
    @Test fun lowerBudgetDuringStartupIsUsedForThisConnection() = runBlocking {
        val platform = AndroidStreamConfiguration({ codec, width, height, fps -> JSONArray().put(localRow(codec, width, height, fps, fps == 30)).toString() }, { 10 })
        val owner = platform.owner
        assertTrue(owner.saveNextStart(StreamPreference(bitrateKbps = 14000, qualityPreset = "超清")) is StreamChangeResult.SavedForNextStart)
        val attempt = owner.begin(auth())
        assertTrue(owner.saveNextStart(owner.streamConfiguration.value.nextPreference.copy(bitrateKbps = 8000, qualityPreset = "高清")) is StreamChangeResult.SavedForNextStart)
        val selected = platform.validate(attempt, offer(Triple(1280, 720, 30)))
        assertEquals(8000, JSONObject(streamOptions(selected, true)).getInt("bitrate_kbps"))
        assertEquals(8000, owner.streamConfiguration.value.nextPreference.bitrateKbps)
        val target = MediaTarget(7u, 1u)
        assertTrue(owner.submitted(attempt.key, target)); assertTrue(owner.streaming(attempt.key, target))
        val before = owner.streamConfiguration.value
        assertTrue(owner.changeCurrent(target, StreamPreference()) is StreamChangeResult.Unsupported)
        assertEquals(before, owner.streamConfiguration.value); assertNull(before.confirmed)
    }
    @Test fun reported1080pDisplayReachesAndroidStartOptions() = runBlocking {
        val platform = AndroidStreamConfiguration({ codec, width, height, fps -> JSONArray().put(localRow(codec, width, height, fps, fps == 30)).toString() })
        val attempt = platform.owner.begin(auth())
        val host = offer(Triple(1280, 720, 60), Triple(1920, 1080, 60))
            .put("display", JSONObject().put("width", 1920).put("height", 1080))
        val resolved = platform.validate(attempt, host)
        val options = JSONObject(streamOptions(resolved, true))
        assertEquals(1920, options.getInt("width"))
        assertEquals(1080, options.getInt("height"))
        assertEquals(resolved, platform.owner.streamConfiguration.value.submittedPreference)
    }

    @Test fun remoteCapabilitiesCannotCombineDimensionsAndFps() {
        val platform = AndroidStreamConfiguration()
        val attempt = platform.owner.begin(auth())
        val capability = platform.capability(attempt,
            offer(Triple(1280, 360, 120), Triple(640, 720, 120), Triple(1920, 1080, 60)), local(listOf(30, 60, 90, 120, 144)), 10)
        assertFalse(capability.supports(StreamMode(1280, 720, 120)))
        assertTrue(capability.supports(StreamMode(1280, 720, 60)))
    }
    @Test fun automaticCodecUsesHighestExactSdrIntersectionAndKeepsSelectedCodecInOptions() = runBlocking {
        val platform = AndroidStreamConfiguration({ codec, width, height, fps ->
            JSONArray().put(localRow(codec, width, height, fps, true).put("implementation", "decoder-$codec")).toString()
        })
        platform.owner.saveNextStart(StreamPreference(fps = 60))
        val attempt = platform.owner.begin(auth())
        val resolved = platform.validate(attempt, offerCodec("h264", Triple(1280, 720, 60))
            .apply { getJSONArray("codecs").put(JSONObject().put("codec", "hevc").put("max_width", 1280)
                .put("max_height", 720).put("max_fps", 60).put("bit_depths", JSONArray().put(8))
                .put("hdr", false).put("hardware", true).put("implementation", "host-hevc"))
                .put(JSONObject().put("codec", "av1").put("max_width", 1280).put("max_height", 720)
                    .put("max_fps", 60).put("bit_depths", JSONArray().put(8)).put("hdr", false)
                    .put("hardware", true).put("implementation", "host-av1")) })
        assertEquals("av1", resolved.codec)
        assertEquals("av1", JSONObject(streamOptions(resolved, false)).getString("codec"))
    }

    @Test fun higherCodecRequiresExactAdvertisedTupleAndHardwareSdr8() {
        val platform = AndroidStreamConfiguration()
        val attempt = platform.owner.begin(auth())
        val capability = platform.capability(attempt, offerCodec("av1", Triple(1280, 720, 60)), local(listOf(60), "av1"), 10)
        assertTrue(capability.supports(StreamMode(1280, 720, 60), "av1"))
        assertFalse(capability.supports(StreamMode(1280, 720, 30), "av1"))
        val softwareHost = offerCodec("av1", Triple(1280, 720, 60)).apply {
            getJSONArray("codecs").getJSONObject(0).put("hardware", false)
        }
        assertFalse(platform.capability(attempt, softwareHost, local(listOf(60), "av1"), 10)
            .supports(StreamMode(1280, 720, 60), "av1"))
    }

    @Test fun higherCodecModesAreIndependentOfLowerFpsDeclarations() {
        val platform = AndroidStreamConfiguration()
        val attempt = platform.owner.begin(auth())
        val rows = JSONArray().put(JSONObject().put("codec", "hevc").put("width", 1280).put("height", 720)
            .put("fps", 30).put("implementation", "decoder-hevc").put("hardware", true)
            .put("device_declared", false).put("supported", false).put("reason", "30 unavailable"))
            .put(JSONObject().put("codec", "hevc").put("width", 1280).put("height", 720)
                .put("fps", 60).put("implementation", "decoder-hevc").put("hardware", true)
                .put("device_declared", true).put("supported", true).put("reason", JSONObject.NULL))
        val capability = platform.capability(attempt, offerCodec("hevc", Triple(1280, 720, 60)), rows, 10)
        assertTrue(capability.supports(StreamMode(1280, 720, 60), "hevc"))
        assertFalse(capability.supports(StreamMode(1280, 720, 30), "hevc"))
    }

    @Test fun highModeRequiresExactLocalEvidence() = runBlocking {
        val platform = AndroidStreamConfiguration({ codec, width, height, fps -> JSONArray().put(localRow(codec, width, height, fps, fps in listOf(30, 60))).toString() }, { 10 })
        platform.owner.saveNextStart(StreamPreference(fps = 120))
        val attempt = platform.owner.begin(auth())
        assertNotNull(runCatching { platform.validate(attempt, offer(Triple(1280, 720, 144))) }.exceptionOrNull())
        val capability = platform.owner.streamConfiguration.value.capability
        assertFalse(capability.supports(StreamMode(1280, 720, 120)))
        assertTrue(capability.modes.filter { it.role == MediaRole.Host && it.codec == "h264" }.all { it.level == StreamModeEvidenceLevel.LegacyOfferEnvelope })
        assertTrue(capability.modes.filter { it.role == MediaRole.Client }.all { it.level == StreamModeEvidenceLevel.DeviceDeclared })
    }
    @Test fun staleOfferAndCallbackCannotAffectNewAttempt() = runBlocking {
        val platform = AndroidStreamConfiguration({ codec, width, height, fps -> JSONArray().put(localRow(codec, width, height, fps, fps == 30)).toString() })
        val first = platform.owner.begin(auth())
        platform.owner.failed(first.key, "失败"); platform.owner.closed(first.key)
        val next = platform.owner.begin(auth(2u))
        assertFalse(platform.owner.submitted(first.key, MediaTarget(7u, 1u)))
        assertNotNull(runCatching { platform.validate(next, offer(Triple(1280, 720, 30))) }.exceptionOrNull())
        assertEquals(next.key, platform.owner.streamConfiguration.value.attempt)
    }
    @Test fun budgetsAndPresetMismatchRejectWithoutClamping() = runBlocking {
        val owner = StreamConfigurationOwner()
        for (value in listOf(StreamPreference(bitrateKbps = 500001, qualityPreset = null),
            StreamPreference(bitrateKbps = 14000, qualityPreset = "高清"), StreamPreference(bitrateKbps = 1999, qualityPreset = null))) {
            assertTrue(owner.saveNextStart(value) is StreamChangeResult.Unsupported)
            assertEquals(StreamPreference(), owner.streamConfiguration.value.nextPreference)
        }
    }
    @Test fun actualDecoderQueryReturnsOneImplementationAndFiniteModes() {
        val modes = JSONArray(MoonlightCapabilities.modeEvidence(1280, 720))
        assertEquals(5, modes.length())
        val names = (0 until modes.length()).map { modes.getJSONObject(it).getString("implementation") }.toSet()
        assertEquals(1, names.size)
        var closed = false
        for (index in 0 until modes.length()) {
            val mode = modes.getJSONObject(index)
            assertEquals(1280, mode.getInt("width")); assertEquals(720, mode.getInt("height"))
            assertEquals(StreamConfigurationPolicy.framesPerSecond[index], mode.getInt("fps"))
            if (!mode.getBoolean("supported")) closed = true
            if (closed) assertFalse(mode.getBoolean("supported"))
        }
    }
}

/** 云端双端入口：复用原真实像素/点击/30秒门槛，只设置下次启动偏好。 */
class StreamConfigurationClientSystemTest {
    @Test fun realConfiguredPeerForRevocation(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("expectNoMedia") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OreachApplication
        val port = app.mediaPort.streamConfigurationPort
        check(port.saveNextStart(port.streamConfiguration.value.nextPreference.copy(
            fps = (args.getString("streamFps") ?: "30").toInt(), bitrateKbps = 14000, qualityPreset = null)) is StreamChangeResult.SavedForNextStart)
        val attempt = requireNotNull(args.getString("attempt"))
        val evidence = JSONObject().put("status", "running")
        try {
            MediaPeerFaultPathTest().realPeer()
            check(app.media.state.value.presented == 0L)
            val configured = port.streamConfiguration.value
            check(configured.confirmed == null)
            check(configured.attempt != null && configured.submittedPreference?.bitrateKbps == 14000)
            check(app.media.state.value.phase == "closed")
            evidence.put("session_id", configured.attempt!!.sessionId)
                .put("authorization_generation", configured.attempt!!.authorizationGeneration.toString())
                .put("presented", app.media.state.value.presented).put("phase", app.media.state.value.phase)
                .put("confirmed", JSONObject.NULL).put("status", "passed")
        } finally { StreamConfigurationEvidence.save("client-stop", attempt, evidence) }
    }
    @Test fun realConfiguredClient() = runConfigured { MediaClientUserPathTest().realClientUserPath() }
    @Test fun realFormalConfiguredClient() = runConfigured { FormalMediaClientTest().realPhoneAppClient() }

    private fun runConfigured(body: () -> Unit): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OreachApplication
        val port = app.mediaPort.streamConfigurationPort
        val selected = port.streamConfiguration.value.nextPreference.copy(
            fps = (args.getString("streamFps") ?: "30").toInt(),
            bitrateKbps = (args.getString("streamBitrateKbps") ?: "14000").toInt(), qualityPreset = null)
        check(port.saveNextStart(selected) is StreamChangeResult.SavedForNextStart)
        val saved = port.streamConfiguration.value.nextPreference
        val attempt = requireNotNull(args.getString("attempt"))
        val evidence = JSONObject().put("status", "running").put("requested", StreamConfigurationEvidence.preference(saved))
        val observation = async(Dispatchers.IO) {
            withTimeout(90_000) {
                while (port.streamConfiguration.value.let {
                    it.phase != StreamConfigurationPhase.StreamingUnconfirmed || it.currentStream?.options == null
                }) delay(50)
            }
            val before = port.streamConfiguration.value
            check(before.submittedPreference?.fps == selected.fps && before.submittedPreference?.bitrateKbps == selected.bitrateKbps)
            check(before.confirmed == null)
            val surfaceField = app.media.javaClass.getDeclaredField("surface").apply { isAccessible = true }
            val surface = surfaceField.getLong(app.media)
            val frames = app.media.state.value.presented
            check(surface > 0)
            evidence.put("context", StreamConfigurationEvidence.context(app)).put("surface_before", surface)
                .put("presented_before", frames).put("submitted_before", StreamConfigurationEvidence.preference(requireNotNull(before.submittedPreference)))
                .put("confirmed", JSONObject.NULL)
            StreamConfigurationEvidence.save("client", attempt, evidence)
            check(port.saveNextStart(before.nextPreference.copy(bitrateKbps = 8000, qualityPreset = "高清")) is StreamChangeResult.SavedForNextStart)
            // S1 启用后，合法 selected 可切换；S0 明确验证目录外配置被拒且保留当前流。
            val rejected = saved.copy(fps = 240, qualityPreset = null)
            check(rejected.mode !in StreamConfigurationPolicy.modes)
            val rejection = port.changeCurrent(requireNotNull(before.attempt?.target), rejected)
            check(rejection is StreamChangeResult.Unsupported)
            check(rejection.reason == StreamConfigurationPolicy.validate(rejected))
            evidence.put("negative_scenario", "unsupported_configuration_keeps_stream")
                .put("rejected_preference", StreamConfigurationEvidence.preference(rejected).put("quality_preset", JSONObject.NULL))
                .put("unsupported_reason", rejection.reason)
                .put("attempt_revision_before", before.attempt!!.attemptRevision)
                .put("stream_revision_before", before.currentStream!!.streamRevision.toString())
            delay(1000)
            check(surfaceField.getLong(app.media) == surface && app.media.objects.contains(surface))
            check(app.media.state.value.presented > frames)
            val after = port.streamConfiguration.value
            check(after.submittedPreference == before.submittedPreference && after.attempt == before.attempt)
            check(after.currentStream == before.currentStream && after.currentChange == before.currentChange && !after.currentStreamRetired)
            evidence.put("attempt_revision_after", after.attempt!!.attemptRevision)
                .put("stream_revision_after", after.currentStream!!.streamRevision.toString())
            evidence.put("surface_after", surfaceField.getLong(app.media)).put("surface_registered", app.media.objects.contains(surface))
                .put("presented_after", app.media.state.value.presented).put("unsupported", true)
                .put("context_after", StreamConfigurationEvidence.context(app))
                .put("submitted_after", StreamConfigurationEvidence.preference(requireNotNull(port.streamConfiguration.value.submittedPreference)))
                .put("next", StreamConfigurationEvidence.preference(port.streamConfiguration.value.nextPreference))
        }
        try { body(); observation.await(); evidence.put("status", "passed") }
        finally { observation.cancelAndJoin(); StreamConfigurationEvidence.save("client", attempt, evidence) }
    }
}
