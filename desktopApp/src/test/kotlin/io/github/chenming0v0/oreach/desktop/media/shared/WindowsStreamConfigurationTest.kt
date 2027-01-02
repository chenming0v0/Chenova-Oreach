// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.media.app.jsonObject
import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WindowsStreamConfigurationTest {
    private fun state(f: SharedMediaFixture) = f.port.streamConfigurationPort.streamConfiguration.value
    private suspend fun capability(f: SharedMediaFixture): StreamConfigurationCapability = WindowsStreamCapabilities.read(
        f.backend.offer(), f.auth, jsonObject(f.backend.request("media.capabilities", "{}")),
        StreamAttemptKey(f.auth.sessionId, f.auth.generation, 7), 1234,
    )

    @Test fun defaultCapabilityHasBothRolesBoundToThisAttemptWithoutConfirmation() = runTest {
        val f = SharedMediaFixture(this)
        val caps = capability(f)
        assertTrue(caps.supports(StreamMode(1280, 720, 30)))
        assertEquals(10, caps.modes.size)
        assertTrue(caps.modes.all { it.owner.endsWith("session/1/7") && it.observedAtMillis == 1234L })
        assertTrue(caps.modes.all { it.level == StreamModeEvidenceLevel.LegacyOfferEnvelope })
        assertEquals(setOf(MediaRole.Client, MediaRole.Host), caps.modes.map { it.role }.toSet())
        assertEquals(2000, caps.minBitrateKbps); assertEquals(500000, caps.maxBitrateKbps)
        assertFalse(caps.canChangeCurrent)
        f.start()
        assertEquals(StreamConfigurationPhase.Submitted, state(f).phase)
        assertNull(state(f).confirmed)
        f.port.present(f.playing().copy(firstFrame = false))
        assertEquals(StreamConfigurationPhase.Submitted, state(f).phase)
        f.port.present(f.playing())
        assertEquals(StreamConfigurationPhase.StreamingUnconfirmed, state(f).phase)
        assertNull(state(f).confirmed)
        f.port.release(f.auth)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
    }

    @Test fun nativeHostAndDecoderSubmitTheSelectedDisplayResolution() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.displaySize = 1920 to 1080
        f.backend.hostCodecs = listOf(streamCodec(), streamCodec(1920, 1080, 60))
        f.backend.clientCodecs = listOf(streamCodec(implementation = "moonlight-ffmpeg-h264-auto-config-v2"),
            streamCodec(1920, 1080, 60, "moonlight-ffmpeg-h264-display-config-v1"))
        f.start()
        val options = jsonObject(f.backend.submittedOptions.single())
        assertEquals(1920, options.getValue("width").jsonPrimitive.int)
        assertEquals(1080, options.getValue("height").jsonPrimitive.int)
        assertEquals(StreamMode(1920, 1080, 30), state(f).submittedPreference?.mode)
        f.port.release(f.auth)
    }

    @Test fun currentHostRejectsEveryHigherCandidateBeforeNativeStart() = runTest {
        for (fps in listOf(60, 90, 120, 144)) {
            val f = SharedMediaFixture(this)
            assertIs<StreamChangeResult.SavedForNextStart>(f.port.streamConfigurationPort.saveNextStart(StreamPreference(fps = fps)))
            assertFailsWith<IllegalStateException> { f.start() }
            assertEquals(StreamConfigurationPhase.Failed, state(f).phase)
            assertEquals(fps, state(f).submittedPreference?.fps)
            assertTrue(state(f).error.orEmpty().contains("可信 host offer"))
            assertTrue(f.backend.submittedOptions.isEmpty())
            assertFalse(state(f).capability.supports(StreamMode(1280, 720, fps)))
            f.port.release(f.auth)
            assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
            assertEquals(fps, state(f).submittedPreference?.fps)
        }
    }

    @Test fun codecRecordsCannotCombineResolutionRateCodecOrBitDepth() {
        val records = listOf(streamCodec(fps = 120), streamCodec(1920, 1080, 60))
        assertNull(WindowsStreamCapabilities.matchingCodec(records, StreamMode(1920, 1080, 120)))
        assertNotNull(WindowsStreamCapabilities.matchingCodec(records, StreamMode(1280, 720, 120)))
        assertNotNull(WindowsStreamCapabilities.matchingCodec(records, StreamMode(1920, 1080, 60)))
        assertNull(WindowsStreamCapabilities.matchingCodec(records, StreamMode(1280, 720, 144)))
        for (record in listOf(streamCodec(codec = "hevc"), streamCodec(depth = 10), streamCodec(width = 640))) {
            assertNull(WindowsStreamCapabilities.matchingCodec(listOf(record), StreamMode(1280, 720, 30)))
        }
    }

    @Test fun automaticSelectionPrefersAdvancedCodecButKeepsH264Fallback() = runTest {
        val f = SharedMediaFixture(this)
        val mode = StreamMode(1280, 720, 30)
        val h264Host = streamCodec(implementation = "host-h264")
        val h264Client = streamCodec(implementation = "moonlight-ffmpeg-h264")
        val hevcHost = streamCodec(implementation = "moonlight-ffmpeg-hardware-exact-config-v1", codec = "hevc", hardware = true)
        val hevcClient = streamCodec(implementation = "moonlight-ffmpeg-hardware-exact-config-v1", codec = "hevc", hardware = true)
        f.backend.hostCodecs = listOf(h264Host, hevcHost)
        f.backend.clientCodecs = listOf(h264Client, hevcClient)
        var caps = capability(f)
        assertEquals("hevc", StreamConfigurationPolicy.selectCodec(mode, caps))
        f.backend.hostCodecs = listOf(h264Host)
        f.backend.clientCodecs = listOf(h264Client)
        caps = capability(f)
        assertEquals("h264", StreamConfigurationPolicy.selectCodec(mode, caps))
    }

    @Test fun advancedCodecsRequireSameExactSdr8HardwareTupleOnBothEndpoints() = runTest {
        val f = SharedMediaFixture(this)
        val mode = StreamMode(1920, 1080, 60)
        f.backend.hostCodecs = listOf(
            streamCodec(1920, 1080, 60, "moonlight-ffmpeg-hardware-exact-config-v1", codec = "av1", hardware = true),
            streamCodec(1920, 1080, 60, "moonlight-ffmpeg-hardware-exact-config-v1", codec = "hevc", hardware = true),
        )
        f.backend.clientCodecs = listOf(
            streamCodec(1920, 1080, 60, "moonlight-ffmpeg-hardware-exact-config-v1", codec = "av1", hardware = true),
            streamCodec(1920, 1080, 60, "moonlight-ffmpeg-hardware-exact-config-v1", codec = "hevc", hardware = true),
        )
        val caps = capability(f)
        assertTrue(caps.supports(mode, "av1"))
        assertTrue(caps.supports(mode, "hevc"))
        assertFalse(caps.supports(mode, "h264"))
        assertEquals("av1", StreamConfigurationPolicy.selectCodec(mode, caps))

        f.backend.clientCodecs = listOf(streamCodec(1920, 1080, 30, "moonlight-ffmpeg-hardware-exact-config-v1", codec = "av1", hardware = true))
        val av1Only = capability(f)
        assertFalse(av1Only.supports(mode, "hevc"))
        assertFalse(av1Only.supports(mode, "av1"))
        assertNull(StreamConfigurationPolicy.selectCodec(mode, av1Only))
    }

    @Test fun advancedCodecRecordsCannotExpandTuplesOrUseSoftwareAndTenBitClaims() {
        val exact = streamCodec(1920, 1080, 60, "moonlight-ffmpeg-hardware-exact-config-v1", codec = "hevc", hardware = true)
        assertNotNull(WindowsStreamCapabilities.matchingCodec(listOf(exact), StreamMode(1920, 1080, 60), "hevc"))
        for (mode in listOf(StreamMode(1280, 720, 30), StreamMode(1920, 1080, 30), StreamMode(1920, 1080, 120))) {
            assertNull(WindowsStreamCapabilities.matchingCodec(listOf(exact), mode, "hevc"))
        }
        assertNull(WindowsStreamCapabilities.matchingCodec(listOf(exact), StreamMode(1920, 1080, 60), "av1"))
        assertNull(WindowsStreamCapabilities.matchingCodec(
            listOf(streamCodec(1920, 1080, 60, "software-av1", codec = "av1")), StreamMode(1920, 1080, 60), "av1"))
        assertNull(WindowsStreamCapabilities.matchingCodec(
            listOf(streamCodec(1920, 1080, 60, "moonlight-ffmpeg-hardware-exact-config-v1", codec = "hevc", depth = 10, hardware = true)),
            StreamMode(1920, 1080, 60), "hevc"))
    }

    @Test fun highHostOfferAndIntegerOrFiniteDecoderMaximaDoNotSupplyExactModeEvidence() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        for (fps in listOf(Int.MAX_VALUE, 144)) {
            f.backend.clientCodecs = listOf(streamCodec(fps = fps, implementation = "moonlight-ffmpeg-h264"))
            val caps = capability(f)
            for (mode in StreamConfigurationPolicy.modes.filter { it.fps > 30 }) {
                assertNull(caps.modes.single { it.mode == mode && it.role == MediaRole.Host }.unsupportedReason)
                assertTrue(caps.modes.single { it.mode == mode && it.role == MediaRole.Client }
                    .unsupportedReason.orEmpty().contains("精确配置证据"))
                assertFalse(caps.supports(mode))
            }
        }
        f.backend.clientCodecs = listOf(streamCodec(implementation = "unknown-decoder"))
        assertFalse(capability(f).supports(StreamMode(1280, 720, 30)))
    }

    @Test fun currentAutoSampleSourceAllowsOnlyDefaultAndNeverClaimsConfigureAccepted() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        f.backend.clientCodecs = listOf(streamCodec(implementation = "moonlight-ffmpeg-h264-auto-sample-v1"))
        val caps = capability(f)
        assertTrue(caps.supports(StreamMode(1280, 720, 30)))
        for (mode in StreamConfigurationPolicy.modes.filter { it.fps > 30 }) {
            val client = caps.modes.single { it.mode == mode && it.role == MediaRole.Client }
            assertTrue(client.unsupportedReason.orEmpty().contains("testOnly 未验证目标 FPS"))
            assertFalse(caps.supports(mode))
        }
        assertTrue(caps.modes.all { it.level == StreamModeEvidenceLevel.LegacyOfferEnvelope })
        f.start(); f.port.present(f.playing())
        assertEquals(StreamConfigurationPhase.StreamingUnconfirmed, state(f).phase)
        assertNull(state(f).confirmed)
        f.port.release(f.auth)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
    }

    @Test fun currentSourceRejectsInflatedIncompleteAndUnsupportedEnvelopes() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        val record = streamCodec(implementation = "moonlight-ffmpeg-h264-auto-sample-v1")
        val invalid = listOf(
            JsonObject(record - "max_fps"), JsonObject(record - "hdr"),
            JsonObject(record + ("max_fps" to JsonPrimitive(60))),
            JsonObject(record + ("max_fps" to JsonPrimitive(144))),
            JsonObject(record + ("max_fps" to JsonPrimitive(Int.MAX_VALUE))),
            JsonObject(record + ("max_width" to JsonPrimitive(1920))),
            JsonObject(record + ("max_height" to JsonPrimitive(1080))),
            JsonObject(record + ("codec" to JsonPrimitive("hevc"))),
            JsonObject(record + ("bit_depths" to JsonArray(listOf(JsonPrimitive(10))))),
            JsonObject(record + ("hdr" to JsonPrimitive(true))),
        )
        for (codec in invalid) {
            f.backend.clientCodecs = listOf(codec)
            val caps = capability(f)
            assertTrue(StreamConfigurationPolicy.modes.none { caps.supports(it) })
            assertTrue(caps.modes.filter { it.role == MediaRole.Client }
                .all { it.unsupportedReason.orEmpty().contains("包络无效") })
        }
    }

    @Test fun missingOldAndForeignProbeSourcesCannotSupplyCandidateEvidence() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        for (implementation in listOf("moonlight-ffmpeg-h264-auto-sample-v0", "foreign-finite-probe", "")) {
            f.backend.clientCodecs = listOf(streamCodec(fps = 144, implementation = implementation))
            assertTrue(StreamConfigurationPolicy.modes.none { capability(f).supports(it) })
        }
        f.backend.clientCodecs = emptyList()
        assertFalse(capability(f).supports(StreamMode(1280, 720, 30)))
        f.backend.clientCodecs = listOf(streamCodec(fps = Int.MAX_VALUE, implementation = "moonlight-ffmpeg-h264"))
        assertTrue(capability(f).supports(StreamMode(1280, 720, 30)))
        assertFalse(capability(f).supports(StreamMode(1280, 720, 120)))
    }

    @Test fun sampleCandidateHolesAndLaterSuccessCannotEnableHighModes() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        f.backend.clientCodecs = listOf(30, 60, 120, 144).map {
            streamCodec(fps = it, implementation = "moonlight-ffmpeg-h264-auto-sample-v1")
        }
        assertTrue(capability(f).supports(StreamMode(1280, 720, 30)))
        for (fps in listOf(60, 90, 120, 144)) {
            assertFalse(capability(f).supports(StreamMode(1280, 720, fps)))
        }
        f.backend.clientCodecs = f.backend.clientCodecs.drop(1)
        assertFalse(capability(f).supports(StreamMode(1280, 720, 30)))
    }

    @Test fun failedAutoProbeReplacesOldSuccessAndHighRejectionNeverStartsNative() = runTest {
        for (fps in listOf(60, 90, 120, 144)) {
            val f = SharedMediaFixture(this)
            f.backend.hostCodecs = listOf(streamCodec(fps = 144))
            f.backend.clientCodecs = listOf(streamCodec(implementation = "moonlight-ffmpeg-h264-auto-sample-v1"))
            f.port.streamConfigurationPort.saveNextStart(StreamPreference(fps = fps))
            assertFailsWith<IllegalStateException> { f.start() }
            assertTrue(state(f).error.orEmpty().contains("testOnly 未验证目标 FPS"))
            assertTrue(f.backend.submittedOptions.isEmpty())
            f.port.release(f.auth)
        }
        val f = SharedMediaFixture(this)
        f.backend.clientCodecs = listOf(streamCodec(implementation = "moonlight-ffmpeg-h264-auto-sample-v1"))
        assertTrue(capability(f).supports(StreamMode(1280, 720, 30)))
        f.port.load()
        f.backend.clientAvailable = false; f.backend.clientCodecs = emptyList()
        assertFailsWith<IllegalStateException> { f.port.start(f.auth) }
        assertTrue(f.backend.submittedOptions.isEmpty())
        f.port.release(f.auth)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
    }

    @Test fun nativeProbeFailureExplainsWhyCurrentCapabilitiesWereInvalidated() = runTest {
        val f = SharedMediaFixture(this)
        val local = jsonObject(f.backend.request("media.capabilities", "{}"))
        val failures = mapOf(
            "desktop_output_changed_during_probe" to "显示设备发生变化",
            "sdl_resources_in_use" to "资源忙",
            "moonlight_bridge_in_use" to "资源忙",
            "decoder_pull_not_ready" to "受控等待",
            "probe_renderer_error" to "配置失败",
            "decoder_or_renderer_initialization_failed" to "初始化失败",
            "capability_probe_exception" to "探测失败",
            "not_probed" to "尚无空闲状态",
        )
        for ((detail, expected) in failures) {
            val client = JsonObject(local.getValue("client").jsonObject + mapOf(
                "available" to JsonPrimitive(false), "codecs" to JsonArray(emptyList()),
                "reason" to buildJsonObject { put("detail", detail) },
            ))
            val caps = WindowsStreamCapabilities.read(f.backend.offer(), f.auth,
                JsonObject(local + ("client" to client)), StreamAttemptKey(f.auth.sessionId, f.auth.generation, 7), 1234)
            assertTrue(caps.modes.filter { it.role == MediaRole.Client }
                .all { it.unsupportedReason.orEmpty().contains(expected) })
            assertFalse(caps.supports(StreamMode(1280, 720, 30)))
        }
    }

    @Test fun realConfigEnvelopeAllowsOnlyItsContinuousPrefixAndKeepsHostEvidence() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        for (maximum in listOf(30, 60, 90, 120, 144)) {
            f.backend.clientCodecs = listOf(streamCodec(fps = maximum, implementation = "moonlight-ffmpeg-h264-auto-config-v2"))
            val caps = capability(f)
            for (mode in StreamConfigurationPolicy.modes) {
                assertEquals(mode.fps <= maximum, caps.supports(mode))
                val client = caps.modes.single { it.mode == mode && it.role == MediaRole.Client }
                assertEquals(if (mode.fps <= maximum) StreamModeEvidenceLevel.ConfigureAccepted
                    else StreamModeEvidenceLevel.LegacyOfferEnvelope, client.level)
            }
            assertTrue(caps.modes.filter { it.role == MediaRole.Host }
                .all { it.level == StreamModeEvidenceLevel.LegacyOfferEnvelope })
        }
    }

    @Test fun realConfigSourceRejectsMalformedAndMultipleEnvelopes() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        val valid = streamCodec(fps = 120, implementation = "moonlight-ffmpeg-h264-auto-config-v2")
        val invalid = listOf(
            JsonObject(valid - "max_fps"), JsonObject(valid - "hdr"),
            JsonObject(valid + ("max_fps" to JsonPrimitive(119))),
            JsonObject(valid + ("max_fps" to JsonPrimitive(Int.MAX_VALUE))),
            JsonObject(valid + ("max_fps" to JsonPrimitive("120"))),
            JsonObject(valid + ("max_width" to JsonPrimitive(1920))),
            JsonObject(valid + ("max_height" to JsonPrimitive(1080))),
            JsonObject(valid + ("codec" to JsonPrimitive("hevc"))),
            JsonObject(valid + ("bit_depths" to JsonArray(listOf(JsonPrimitive(8), JsonPrimitive(10))))),
            JsonObject(valid + ("hdr" to JsonPrimitive(true))),
        )
        for (records in invalid.map { listOf(it) } + listOf(listOf(valid, valid), listOf(valid, streamCodec()))) {
            f.backend.clientCodecs = records
            val caps = capability(f)
            assertTrue(StreamConfigurationPolicy.modes.none { caps.supports(it) })
            assertTrue(caps.modes.none { it.level == StreamModeEvidenceLevel.ConfigureAccepted })
        }
    }

    @Test fun realConfigHighStartUsesRequestedFpsWithoutConfirmingThroughput() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 120))
        f.backend.clientCodecs = listOf(streamCodec(fps = 120, implementation = "moonlight-ffmpeg-h264-auto-config-v2"))
        f.port.streamConfigurationPort.saveNextStart(StreamPreference(fps = 120))
        f.start()
        assertEquals(120, jsonObject(f.backend.startedOptions).getValue("fps").jsonPrimitive.int)
        assertEquals(StreamConfigurationPhase.Submitted, state(f).phase)
        assertNull(state(f).confirmed)
        f.port.present(f.playing())
        assertEquals(StreamConfigurationPhase.StreamingUnconfirmed, state(f).phase)
        assertNull(state(f).confirmed)
        f.port.release(f.auth)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
    }

    @Test fun realConfigCannotBypassHostLimitOrARefreshedFailure() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.clientCodecs = listOf(streamCodec(fps = 144, implementation = "moonlight-ffmpeg-h264-auto-config-v2"))
        f.port.streamConfigurationPort.saveNextStart(StreamPreference(fps = 120))
        assertFailsWith<IllegalStateException> { f.start() }
        assertTrue(f.backend.submittedOptions.isEmpty())
        f.port.release(f.auth)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        assertTrue(capability(f).supports(StreamMode(1280, 720, 120)))
        f.backend.clientAvailable = false
        val caps = capability(f)
        assertFalse(caps.supports(StreamMode(1280, 720, 120)))
        assertTrue(caps.modes.none { it.level == StreamModeEvidenceLevel.ConfigureAccepted })
        assertFailsWith<IllegalStateException> { f.port.start(f.auth) }
        assertTrue(f.backend.submittedOptions.isEmpty())
        f.port.release(f.auth)
    }

    @Test fun realConfigTruncationAndUnknownVersionsCannotFillMissingModes() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.hostCodecs = listOf(streamCodec(fps = 144))
        // native 在90失败时只发布60，即使120/144随后成功也不能跨过缺口。
        f.backend.clientCodecs = listOf(streamCodec(fps = 60, implementation = "moonlight-ffmpeg-h264-auto-config-v2"))
        assertTrue(capability(f).supports(StreamMode(1280, 720, 60)))
        assertFalse(capability(f).supports(StreamMode(1280, 720, 120)))
        for (source in listOf("moonlight-ffmpeg-h264-auto-config-v1", "moonlight-ffmpeg-h264-auto-config-v3")) {
            f.backend.clientCodecs = listOf(streamCodec(fps = 144, implementation = source))
            assertTrue(StreamConfigurationPolicy.modes.none { capability(f).supports(it) })
        }
    }

    @Test fun preferenceSavedBeforeDispatcherEntryReachesTheNativeRequest() = runTest {
        val f = SharedMediaFixture(this); f.port.load()
        val starting = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { f.port.start(f.auth) }
        assertEquals(StreamConfigurationPhase.Starting, state(f).phase)
        assertEquals(8000, state(f).submittedPreference?.bitrateKbps)
        assertIs<StreamChangeResult.SavedForNextStart>(f.port.streamConfigurationPort.saveNextStart(
            state(f).nextPreference.copy(bitrateKbps = 14000, qualityPreset = "超清")))
        assertEquals(f.accepted, starting.await())
        assertEquals(14000, jsonObject(f.backend.startedOptions).getValue("bitrate_kbps").jsonPrimitive.int)
        f.port.release(f.auth)
    }

    @Test fun savesBeforeNativeSubmissionReachThisStartAndLaterSavesReachNextStart() = runTest {
        for (wait in listOf("takeover", "surface", "offer", "capability", "native")) {
            val f = SharedMediaFixture(this); f.port.load()
            val gate = CompletableDeferred<Unit>()
            when (wait) {
                "takeover" -> f.backend.takeoverGate = gate
                "surface" -> f.surface.readyGate = gate
                "offer" -> f.backend.offerGate = gate
                "capability" -> f.backend.capabilityGate = gate
                "native" -> f.backend.startGate = gate
            }
            val starting = backgroundScope.async { f.port.start(f.auth) }
            runCurrent()
            val frozen = state(f).submittedPreference
            val key = state(f).attempt
            assertIs<StreamChangeResult.SavedForNextStart>(f.port.streamConfigurationPort.saveNextStart(
                state(f).nextPreference.copy(bitrateKbps = 14000, qualityPreset = "超清")))
            assertEquals(frozen, state(f).submittedPreference)
            gate.complete(Unit); starting.await()
            assertEquals(if (wait == "native") 8000 else 14000, jsonObject(f.backend.startedOptions).getValue("bitrate_kbps").jsonPrimitive.int)
            val oldPlaying = f.playing()
            val oldFailure = f.surface.failure
            f.port.release(f.auth)
            val nextAuth = f.auth.copy(routeId = "next-route", sessionId = "next-session", generation = 2u)
            f.backend.mediaId = 42u
            f.port.start(nextAuth)
            assertEquals(14000, jsonObject(f.backend.startedOptions).getValue("bitrate_kbps").jsonPrimitive.int)
            assertEquals(1L, state(f).submittedPreference?.revision)
            assertEquals(requireNotNull(key).attemptRevision + 1, state(f).attempt?.attemptRevision)
            assertEquals(nextAuth.generation, state(f).attempt?.authorizationGeneration)
            val before = state(f)
            f.port.present(oldPlaying); oldFailure(IllegalStateException("旧窗口错误")); runCurrent()
            assertEquals(before, state(f))
            assertEquals(2, f.calls.count { it == "takeover" })
            assertEquals(2, f.calls.count { it == "create-surface" })
            f.port.release(nextAuth)
        }
    }

    @Test fun activeChangeAndInvalidSaveLeavePresentationAndResourcesIntact() = runTest {
        val f = SharedMediaFixture(this); f.start(); f.port.present(f.playing())
        val beforeCalls = f.calls.toList()
        val before = state(f)
        val configurations = StreamConfigurationStore(f.port.streamConfigurationPort)
        assertIs<StreamChangeResult.Unsupported>(configurations.changeCurrent(f.target, StreamPreference(fps = 120)))
        val stale = assertIs<StreamChangeResult.Unsupported>(configurations.changeCurrent(
            f.target.copy(mediaId = 99u), StreamPreference()))
        assertTrue(stale.reason.contains("失效"))
        assertIs<StreamChangeResult.Unsupported>(configurations.saveNextStart(StreamPreference(bitrateKbps = 500001, qualityPreset = null)))
        assertEquals(before, state(f)); assertEquals(beforeCalls, f.calls)
        assertFalse(f.surface.disposed); assertTrue(f.surface.active())
        assertIs<StreamChangeResult.SavedForNextStart>(configurations.saveNextStart(
            before.nextPreference.copy(bitrateKbps = 14000, qualityPreset = "超清")))
        assertEquals(before.submittedPreference, state(f).submittedPreference)
        assertEquals(before.phase, state(f).phase)
        assertIs<StreamChangeResult.Failed>(configurations.saveNextStart(before.nextPreference))
        assertEquals(14000, state(f).nextPreference.bitrateKbps)
        assertEquals(beforeCalls, f.calls)
        f.port.release(f.auth)
    }

    @Test fun capabilitiesAreRefreshedAndUnavailableDecoderCannotStart() = runTest {
        val f = SharedMediaFixture(this); f.port.load()
        f.backend.clientAvailable = false
        assertFailsWith<IllegalStateException> { f.port.start(f.auth) }
        assertTrue(f.backend.submittedOptions.isEmpty())
        assertTrue(state(f).error.orEmpty().contains("本机解码器当前不可用"))
        assertEquals(2, f.calls.count { it == "media.capabilities" })
        f.port.release(f.auth)
    }

    @Test fun foreignTrustedOfferFailsWithoutNativeStart() = runTest {
        val f = SharedMediaFixture(this); f.backend.offerSessionId = "old-session"
        assertFailsWith<IllegalStateException> { f.start() }
        assertTrue(f.backend.submittedOptions.isEmpty())
        assertEquals(StreamConfigurationPhase.Failed, state(f).phase)
        assertTrue(state(f).error.orEmpty().contains("offer上下文不匹配"))
        f.port.release(f.auth)
    }

    @Test fun nativeStartFailureKeepsRequestAndErrorUntilFullRelease() = runTest {
        val f = SharedMediaFixture(this)
        f.port.streamConfigurationPort.saveNextStart(StreamPreference(bitrateKbps = 14000, qualityPreset = "超清"))
        f.backend.startFailure = "decoder_unavailable: configure failed"
        assertFailsWith<IllegalStateException> { f.start() }
        assertEquals(StreamConfigurationPhase.Failed, state(f).phase)
        assertTrue(state(f).error.orEmpty().contains("原生启动：decoder_unavailable"))
        assertEquals(14000, state(f).submittedPreference?.bitrateKbps)
        assertNull(state(f).confirmed)
        f.backend.releaseBusy = true
        assertFailsWith<IllegalStateException> { f.port.release(f.auth) }
        assertEquals(StreamConfigurationPhase.Failed, state(f).phase)
        assertFailsWith<IllegalStateException> { f.port.start(f.auth.copy(generation = 2u)) }
        f.backend.releaseBusy = false; f.port.release(f.auth)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
        assertTrue(state(f).error.orEmpty().contains("decoder_unavailable"))
        f.backend.startFailure = null
        f.port.start(f.auth.copy(sessionId = "second", generation = 2u))
        assertEquals(StreamConfigurationPhase.Submitted, state(f).phase)
        assertNull(state(f).error)
        f.port.release(f.backend.currentAuth)
    }

    @Test fun cancellationDuringCapabilityReadCannotPublishCapabilityOrStart() = runTest {
        val f = SharedMediaFixture(this); f.port.load()
        f.backend.capabilityGate = CompletableDeferred()
        val starting = backgroundScope.async { runCatching { f.port.start(f.auth) } }
        runCurrent(); f.port.interrupt(f.auth)
        f.backend.capabilityGate!!.complete(Unit)
        assertTrue(starting.await().isFailure)
        assertTrue(state(f).capability.modes.isEmpty())
        assertTrue(f.backend.submittedOptions.isEmpty())
        f.port.release(f.auth)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
    }

    @Test fun lateAcceptedTargetIsOnlyUsedForCleanup() = runTest {
        val f = SharedMediaFixture(this); f.port.load()
        f.backend.startGate = CompletableDeferred()
        val starting = backgroundScope.async { f.port.start(f.auth) }
        runCurrent(); f.port.interrupt(f.auth)
        f.backend.startGate!!.complete(Unit)
        assertEquals(f.accepted, starting.await())
        assertEquals(StreamConfigurationPhase.Starting, state(f).phase)
        assertNull(state(f).attempt?.target)
        f.port.present(f.playing())
        assertEquals(StreamConfigurationPhase.Starting, state(f).phase)
        f.port.release(f.auth)
        assertTrue("media.stop" in f.calls)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
        val closed = state(f)
        f.port.present(f.playing())
        assertEquals(closed, state(f))
    }

    @Test fun busyUnregisterDoesNotCloseConfigurationUntilRetryCompletes() = runTest {
        val f = SharedMediaFixture(this); f.start(); f.surface.unregisterBusy = true
        assertFailsWith<IllegalStateException> { f.port.release(f.auth) }
        assertEquals(StreamConfigurationPhase.Submitted, state(f).phase)
        assertFalse(f.surface.disposed)
        f.port.present(f.playing())
        assertEquals(StreamConfigurationPhase.Submitted, state(f).phase)
        f.surface.unregisterBusy = false; f.port.release(f.auth)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
    }

    @Test fun rejectedEntryReleasesConfigurationReservationAndHostDoesNotBeginClientAttempt() = runTest {
        val f = SharedMediaFixture(this)
        assertFailsWith<IllegalStateException> { f.port.start(f.auth) }
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
        assertFalse("takeover" in f.calls)
        f.start(MediaRole.Host)
        assertEquals(StreamConfigurationPhase.Closed, state(f).phase)
        f.port.release(f.auth.copy(role = MediaRole.Host))
        f.start(); assertEquals(StreamConfigurationPhase.Submitted, state(f).phase)
        f.port.release(f.auth)
    }

    @Test fun runtimeFailureCannotTurnARequestIntoConfirmedStream() = runTest {
        val f = SharedMediaFixture(this); f.start(); f.port.present(f.playing())
        f.port.present(f.playing().copy(notice = Notice("decoder_unavailable", "解码器运行失败")))
        assertEquals(StreamConfigurationPhase.Failed, state(f).phase)
        assertTrue(state(f).error.orEmpty().contains("解码器运行失败"))
        f.port.present(f.playing())
        assertEquals(StreamConfigurationPhase.Failed, state(f).phase)
        assertNull(state(f).confirmed)
        f.port.release(f.auth)
    }
}
