// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class StreamConfigurationTest {
    @Test fun defaultOptionsKeepExistingV1PayloadAndAudioPolicy() {
        val expected = parseObject("""{"width":1280,"height":720,"fps":30,"bitrate_kbps":8000,"codec":"h264","bit_depth":8,"hdr":false,"audio":"muted","packet_size":1024}""")
        assertEquals(expected, parseObject(StreamConfigurationPolicy.options(StreamPreference(), false)))
        assertEquals("stereo", parseObject(StreamConfigurationPolicy.options(StreamPreference(), true)).text("audio"))
    }

    @Test fun currentModeChangePreservesCodecAndRejectsUnnegotiatedCodecSwitch() {
        val hevc = CurrentStreamOptions(1280, 720, 30, 8000u, "hevc", 8, false, "muted", 1024)
        val changed = hevc.changed(StreamPreference(fps = 60, codec = "hevc"))
        assertEquals("hevc", changed?.codec)
        assertEquals(60, changed?.fps)
        assertNull(hevc.changed(StreamPreference(fps = 60, codec = "av1")))
        assertNull(hevc.changed(StreamPreference(fps = 60, codec = "h264")))
        val av1 = CurrentStreamOptions(1280, 720, 30, 8000u, "av1", 8, false, "muted", 1024)
        assertEquals("av1", av1.changed(StreamPreference(fps = 60))?.codec)
        assertNull(CurrentStreamOptions(1280, 720, 30, 8000u, "hevc", 10, false, "muted", 1024)
            .changed(StreamPreference(fps = 60)))
    }

    @Test fun automaticCodecUsesExactHostClientModeIntersectionAndLegacyFallback() {
        val mode = StreamMode(1920, 1080, 60)
        val rows = listOf(
            proof(mode, MediaRole.Host, "av1"), proof(mode, MediaRole.Client, "av1"),
            proof(mode, MediaRole.Host, "hevc"), proof(mode, MediaRole.Client, "hevc"),
            proof(mode, MediaRole.Host, "h264"), proof(mode, MediaRole.Client, "h264"),
        )
        val caps = StreamConfigurationCapability(modes = rows, canConfigureNextStart = true)
        assertEquals("av1", StreamConfigurationPolicy.selectCodec(mode, caps))
        assertEquals("hevc", StreamConfigurationPolicy.selectCodec(mode, caps, "hevc"))
        assertEquals("hevc", StreamConfigurationPolicy.selectCodec(mode, caps.copy(modes = rows.map {
            if (it.codec == "av1") it.copy(hardware = false) else it
        })))
        assertNull(StreamConfigurationPolicy.selectCodec(mode, caps.copy(modes = rows.filter {
            it.codec == "av1"
        }.map { it.copy(hardware = false) })))
        assertEquals("hevc", StreamConfigurationPolicy.resolve(StreamPreference(width = mode.width, height = mode.height,
            fps = mode.fps, bitrateKbps = 14000, qualityPreset = null, codec = "hevc"), StreamResolution(mode.width, mode.height), caps).codec)
        assertEquals("av1", parseObject(StreamConfigurationPolicy.options(
            StreamPreference(width = mode.width, height = mode.height, fps = mode.fps, bitrateKbps = 14000,
                qualityPreset = null, codec = "av1"), false)).text("codec"))

        val mismatched = caps.copy(modes = rows.filterNot { it.role == MediaRole.Client && it.codec == "av1" })
        assertEquals("hevc", StreamConfigurationPolicy.selectCodec(mode, mismatched))
        val legacy = capability(mode)
        assertEquals("h264", StreamConfigurationPolicy.selectCodec(mode, legacy))
        assertNull(StreamConfigurationPolicy.selectCodec(StreamMode(mode.width, mode.height, 30), legacy))
        assertNotNull(StreamConfigurationPolicy.validateForStart(StreamPreference(width = mode.width,
            height = mode.height, fps = mode.fps, bitrateKbps = 14000, qualityPreset = null, codec = "av1"),
            caps.copy(modes = rows.filterNot { it.codec == "av1" })))
    }

    @Test fun saved720pFollowsEachHostAndKeepsManualBitrate() {
        val saved = StreamPreference(fps = 60, bitrateKbps = 12345, qualityPreset = null)
        val fallback = capability(saved.mode)
        for (size in listOf(StreamResolution(1920, 1080), StreamResolution(2560, 1440), StreamResolution(1080, 2400))) {
            val native = saved.atResolution(size)
            val caps = capability(native.mode).let { it.copy(modes = it.modes + fallback.modes) }
            assertEquals(native.copy(codec = "h264"), StreamConfigurationPolicy.resolve(saved, size, caps))
            assertEquals(saved.copy(codec = "h264"), StreamConfigurationPolicy.resolve(native, size, fallback))
        }
        val uhd = StreamResolution(3840, 2160)
        val auto = StreamPreference(fps = 144, qualityPreset = "自动").atResolution(uhd)
        assertEquals(119439, auto.bitrateKbps)
        assertNull(StreamConfigurationPolicy.validate(auto))
    }

    @Test fun qualityAndBitrateHaveOneConversionWithoutSilentClamping() {
        val high = StreamPreference(bitrateKbps = 14 * 1000, qualityPreset = "超清")
        assertNull(StreamConfigurationPolicy.validate(high))
        assertEquals(14000L, parseObject(StreamConfigurationPolicy.options(high, false)).integer("bitrate_kbps"))
        assertNotNull(StreamConfigurationPolicy.validate(high.copy(bitrateKbps = 14)))
        assertNull(StreamConfigurationPolicy.validate(high.copy(bitrateKbps = 30000, qualityPreset = "原画")))
        assertNotNull(StreamConfigurationPolicy.validate(high.copy(qualityPreset = "高清")))
        for (kbps in listOf(2000, 20000, 20001, 30000, 100000, 500000)) {
            val custom = high.copy(bitrateKbps = kbps, qualityPreset = null)
            assertNull(StreamConfigurationPolicy.validate(custom))
            assertNull(StreamConfigurationPolicy.validateForStart(custom, capability(custom.mode)))
            assertEquals(kbps.toLong(), parseObject(StreamConfigurationPolicy.options(custom, false)).integer("bitrate_kbps"))
        }
        for (kbps in listOf(1999, 500001)) {
            assertFailsWith<IllegalArgumentException> {
                StreamConfigurationPolicy.options(high.copy(bitrateKbps = kbps, qualityPreset = null), false)
            }
        }
    }

    @Test fun automaticBitrateFollowsUpstreamDefaultFormulaAtEveryRate() {
        val auto = StreamPreference(qualityPreset = StreamConfigurationPolicy.autoQuality)
        assertEquals(2764, StreamConfigurationPolicy.defaultBitrateKbps(StreamMode(1280, 720, 30)))
        for (fps in StreamConfigurationPolicy.framesPerSecond) {
            val mode = StreamMode(1280, 720, fps)
            val selected = auto.withFps(fps)
            assertEquals(StreamConfigurationPolicy.defaultBitrateKbps(mode), selected.bitrateKbps)
            assertEquals(fps, selected.fps)
            assertNull(StreamConfigurationPolicy.validate(selected))
        }
        assertEquals(11059, auto.withFps(120).bitrateKbps)
        assertEquals(13271, auto.withFps(144).bitrateKbps)
        // 固定预设与自定义码率不随帧率改写。
        assertEquals(8000, StreamPreference(qualityPreset = "高清").withFps(120).bitrateKbps)
        assertEquals(12345, StreamPreference(bitrateKbps = 12345, qualityPreset = null).withFps(120).bitrateKbps)
        assertNotNull(StreamConfigurationPolicy.validate(auto.withFps(120).copy(bitrateKbps = 8000)))
    }

    @Test fun allCandidateRatesRequireBothExactRoleTuples() {
        assertEquals(listOf(30, 60, 90, 120, 144), StreamConfigurationPolicy.framesPerSecond)
        val capability = capability(StreamMode(1280, 720, 30))
        for (fps in StreamConfigurationPolicy.framesPerSecond) {
            val reason = StreamConfigurationPolicy.validateForStart(StreamPreference(fps = fps), capability)
            assertEquals(fps != 30, reason != null)
        }
    }

    @Test fun differentResolutionAndRateClaimsCannotBeCombined() {
        val mode = StreamMode(1280, 720, 120)
        val evidence = listOf(proof(mode, MediaRole.Host), proof(StreamMode(1920, 1080, 60), MediaRole.Client))
        assertFalse(StreamConfigurationCapability(modes = evidence, canConfigureNextStart = true).supports(mode))
        assertFalse(capability(mode).copy(modes = capability(mode).modes.map {
            if (it.role == MediaRole.Client) it.copy(unsupportedReason = "当前解码器拒绝") else it
        }).supports(mode))
    }

    @Test fun platformBudgetCanNarrowProductPolicyWithoutFakingSupport() {
        val cap = capability(StreamMode(1280, 720, 30)).copy(maxBitrateKbps = 10000)
        assertNotNull(StreamConfigurationPolicy.validateForStart(StreamPreference(bitrateKbps = 14000, qualityPreset = "超清"), cap))
        assertNull(StreamConfigurationPolicy.validateForStart(StreamPreference(), cap))
        assertNotNull(StreamConfigurationPolicy.validateForStart(StreamPreference(), cap.copy(canConfigureNextStart = false)))
    }

    @Test fun selectionAtOfferUsesLatestSaveAndThenKeepsTheSubmittedOptions() = runTest {
        val owner = StreamConfigurationOwner()
        val started = owner.begin(MEDIA_AUTH)
        val saved = owner.saveNextStart(owner.streamConfiguration.value.nextPreference.copy(bitrateKbps = 14000, qualityPreset = "超清"))
        assertEquals(StreamChangeResult.SavedForNextStart(1), saved)
        assertEquals(8000, started.preference.bitrateKbps)
        assertEquals(8000, owner.streamConfiguration.value.submittedPreference?.bitrateKbps)
        val selected = owner.selectForStart(started.key, capability(started.preference.mode), null)
        assertEquals(14000, selected?.bitrateKbps)
        assertTrue(owner.submitted(started.key, MediaTarget(7u, MEDIA_AUTH.generation)))
        assertEquals(selected, owner.streamConfiguration.value.submittedPreference)
        assertEquals(14000, owner.streamConfiguration.value.nextPreference.bitrateKbps)
        assertEquals("超清", owner.streamConfiguration.value.nextPreference.qualityPreset)
        assertNull(owner.streamConfiguration.value.nextPreference.codec)
        assertNull(owner.streamConfiguration.value.confirmed)
        assertTrue(owner.closed(started.key))
        val next = owner.begin(MEDIA_AUTH.copy(sessionId = "next-session"))
        assertEquals(14000, next.preference.bitrateKbps)
        assertTrue(next.key.attemptRevision > started.key.attemptRevision)
    }

    @Test fun stalePreferenceCannotOverwriteNewerUserSelection() = runTest {
        val owner = StreamConfigurationOwner()
        val old = owner.streamConfiguration.value.nextPreference
        owner.saveNextStart(old.copy(bitrateKbps = 14000, qualityPreset = "超清"))
        assertIs<StreamChangeResult.Failed>(owner.saveNextStart(old))
        assertEquals(14000, owner.streamConfiguration.value.nextPreference.bitrateKbps)
    }

    @Test fun acceptedOperationAndFirstFrameDoNotConfirmEncoderParameters() {
        val owner = StreamConfigurationOwner()
        val start = owner.begin(MEDIA_AUTH)
        val target = MediaTarget(7u, MEDIA_AUTH.generation)
        assertTrue(owner.capabilities(start.key, capability(start.preference.mode)))
        assertTrue(owner.submitted(start.key, target))
        assertEquals(StreamConfigurationPhase.Submitted, owner.streamConfiguration.value.phase)
        assertTrue(owner.streaming(start.key, target))
        assertEquals(StreamConfigurationPhase.StreamingUnconfirmed, owner.streamConfiguration.value.phase)
        assertNull(owner.streamConfiguration.value.confirmed)
    }

    @Test fun oldAttemptWrongGenerationAndWrongTargetCannotReanimateStream() {
        val owner = StreamConfigurationOwner()
        val old = owner.begin(MEDIA_AUTH)
        assertFalse(owner.submitted(old.key, MediaTarget(7u, 2u)))
        assertTrue(owner.closed(old.key))
        assertFalse(owner.submitted(old.key, MediaTarget(7u, 1u)))
        val current = owner.begin(MEDIA_AUTH)
        assertFalse(owner.failed(old.key, "旧流迟到失败"))
        assertFalse(owner.capabilities(current.key.copy(sessionId = "other"), capability(current.preference.mode)))
        assertTrue(owner.submitted(current.key, MediaTarget(8u, 1u)))
        assertFalse(owner.streaming(current.key, MediaTarget(7u, 1u)))
        assertEquals(StreamConfigurationPhase.Submitted, owner.streamConfiguration.value.phase)
    }

    @Test fun failedAttemptRequiresActualReleaseBeforeNextStart() {
        val owner = StreamConfigurationOwner()
        val start = owner.begin(MEDIA_AUTH)
        assertTrue(owner.failed(start.key, "编码器拒绝配置"))
        assertFailsWith<IllegalStateException> { owner.begin(MEDIA_AUTH) }
        assertFalse(owner.streaming(start.key, MediaTarget(7u, 1u)))
        assertTrue(owner.closed(start.key))
        assertEquals(StreamConfigurationPhase.Starting, owner.begin(MEDIA_AUTH).let { owner.streamConfiguration.value.phase })
    }

    @Test fun unsupportedCurrentChangeKeepsMediaAuthorizationAndDoesNotStop() = runTest {
        val engine = MediaTestEngine()
        val delegate = MediaTestPort()
        val owner = StreamConfigurationOwner()
        val port = object : MediaPlatformPort by delegate {
            override val streamConfigurationPort: StreamConfigurationPort = owner
        }
        val media = MediaStore(engine, this, port)
        media.authorized(MEDIA_AUTH); runCurrent()
        val before = media.state.value
        val callCount = engine.calls.size
        assertIs<StreamChangeResult.Unsupported>(media.streamConfigurations.changeCurrent(requireNotNull(before.target), StreamPreference(fps = 120)))
        runCurrent()
        assertEquals(before, media.state.value)
        assertEquals(callCount, engine.calls.size)
        assertEquals(0, delegate.interrupts)
        assertEquals(0, delegate.releases)
    }

    @Test fun absentPlatformAndSaveFailureStayOutsideMediaFailurePath() = runTest {
        assertIs<StreamChangeResult.Unsupported>(StreamConfigurationStore(null).saveNextStart(StreamPreference()))
        val owner = StreamConfigurationOwner()
        val failing = object : StreamConfigurationPort by owner {
            override suspend fun saveNextStart(value: StreamPreference): StreamChangeResult = error("平台保存失败")
        }
        assertIs<StreamChangeResult.Failed>(StreamConfigurationStore(failing).saveNextStart(StreamPreference()))
        val cancelled = object : StreamConfigurationPort by owner {
            override suspend fun saveNextStart(value: StreamPreference): StreamChangeResult = throw CancellationException("停止")
        }
        assertFailsWith<CancellationException> { StreamConfigurationStore(cancelled).saveNextStart(StreamPreference()) }
    }

    private fun proof(mode: StreamMode, role: MediaRole, codec: String = "h264") = StreamModeEvidence(mode, "fixture-$codec", role,
        StreamModeEvidenceLevel.ConfigureAccepted, "fixture-owner", 1000, codec = codec, hardware = codec != "h264")
    private fun capability(mode: StreamMode) = StreamConfigurationCapability(
        modes = listOf(proof(mode, MediaRole.Host), proof(mode, MediaRole.Client)), canConfigureNextStart = true)
}
