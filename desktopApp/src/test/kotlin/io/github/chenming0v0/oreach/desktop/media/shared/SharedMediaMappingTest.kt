// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import io.github.chenming0v0.oreach.desktop.media.app.jsonObject
import kotlin.test.*
import kotlinx.serialization.json.*

class SharedMediaMappingTest {
    private val auth = MediaAuthorization("route", "profile", "session", "peer", "key", MediaRole.Client, ULong.MAX_VALUE, 123)
    @Test fun bindingPreservesEveryIdentityAndUnsignedGeneration() {
        val value = auth.binding()
        assertEquals(auth.routeId, value.routeId); assertEquals(auth.profileId, value.profileId)
        assertEquals(auth.sessionId, value.sessionId); assertEquals(auth.peerDeviceId, value.peerDeviceId)
        assertEquals(auth.peerPublicKey, value.peerPublicKey); assertEquals(ULong.MAX_VALUE, value.generation)
        assertEquals("media_session", value.grant); assertEquals(PlatformMediaRole.CLIENT, value.role)
        assertEquals(PlatformMediaRole.HOST, auth.copy(role = MediaRole.Host).binding().role)
    }
    @Test fun acceptedPreservesUnsignedIdsAndRejectsMismatchedGeneration() {
        val json = """{"schema_version":1,"operation_id":9,"media_id":18446744073709551615,"generation":18446744073709551615}"""
        assertEquals(MediaTarget(ULong.MAX_VALUE, ULong.MAX_VALUE), acceptedTarget(json, auth))
        assertFailsWith<IllegalStateException> { acceptedTarget(json, auth.copy(generation = 1u)) }
        assertFailsWith<IllegalStateException> { acceptedTarget(json.replace("\"operation_id\":9", "\"operation_id\":0"), auth) }
    }
    @Test fun snapshotCannotCloseAnotherSessionOrRole() {
        val raw = """{"schema_version":1,"context":{"media_id":3,"generation":18446744073709551615,"session_id":"other"},"role":"client","phase":"closed"}"""
        assertFailsWith<IllegalStateException> { checkedSnapshot(raw, auth, MediaTarget(3u, ULong.MAX_VALUE)) }
        assertFailsWith<IllegalStateException> { checkedSnapshot(raw.replace("other", "session").replace("client", "host"), auth, MediaTarget(3u, ULong.MAX_VALUE)) }
    }
    @Test fun inputIsDisabledUnlessTrustedOfferPermitsKeyboardAndMouse() {
        val raw = """{"schema_version":1,"session_id":"session","generation":18446744073709551615,"role":"host","input":{"absolute_mouse":true,"mouse_buttons":true,"scroll":true,"raw_keyboard":false}}"""
        assertFalse(inputSupported(raw, auth))
        assertTrue(inputSupported(raw.replace("false", "true"), auth))
        assertFailsWith<IllegalStateException> { inputSupported(raw, auth.copy(sessionId = "other")) }
    }
    @Test fun clientDefaultPreservesEveryV1FieldAndAudioPolicy() {
        for (audio in listOf(true, false)) {
            val original = jsonObject("""{"width":1280,"height":720,"fps":30,"bitrate_kbps":8000,"codec":"h264","bit_depth":8,"hdr":false,"packet_size":1024,"audio":"${if (audio) "stereo" else "muted"}"}""")
            assertEquals(original, jsonObject(clientOptions(StreamPreference(), audio)))
        }
    }
    @Test fun qualityAndCustomBudgetReachJsonInKbpsWithoutClamping() {
        val high = StreamPreference(bitrateKbps = 14000, qualityPreset = "超清")
        assertEquals(JsonPrimitive(14000), jsonObject(clientOptions(high, true))["bitrate_kbps"])
        val custom = high.copy(bitrateKbps = 12345, qualityPreset = null)
        assertEquals(JsonPrimitive(12345), jsonObject(clientOptions(custom, false))["bitrate_kbps"])
        for (invalid in listOf(high.copy(bitrateKbps = 14), high.copy(bitrateKbps = 500001, qualityPreset = null),
            high.copy(qualityPreset = "高清"))) {
            assertFailsWith<IllegalArgumentException> { clientOptions(invalid, true) }
        }
        assertEquals(JsonPrimitive(30000), jsonObject(clientOptions(high.copy(bitrateKbps = 30000, qualityPreset = "原画"), false))["bitrate_kbps"])
        assertEquals(JsonPrimitive(500000), jsonObject(clientOptions(custom.copy(bitrateKbps = 500000), false))["bitrate_kbps"])
        val auto = StreamPreference(qualityPreset = "自动",
            bitrateKbps = StreamConfigurationPolicy.defaultBitrateKbps(StreamMode(1280, 720, 30)))
        assertEquals(JsonPrimitive(2764), jsonObject(clientOptions(auto, true))["bitrate_kbps"])
        assertEquals(JsonPrimitive(11059), jsonObject(clientOptions(
            StreamPreference(fps = 120, bitrateKbps = 11059, qualityPreset = "自动"), true))["bitrate_kbps"])
    }
    @Test fun hostOptionsUseRealDisplayInventory() {
        val caps = jsonObject("""{"host":{"available":true,"audio":{"system_capture":true,"modes":["muted","stereo"]},"displays":[{"display_id":"DISPLAY-A"}]}}""")
        assertEquals("DISPLAY-A", jsonObject(hostOptions(caps, "DISPLAY-A"))["display_id"]?.let { it.toString().trim('"') })
        assertEquals("stereo", jsonObject(hostOptions(caps, "DISPLAY-A"))["audio"]?.let { it.toString().trim('"') })
        val muted = jsonObject("""{"host":{"available":true,"audio":{"system_capture":false,"modes":["muted"]},"displays":[]}}""")
        assertEquals("muted", jsonObject(hostOptions(muted, "DISPLAY-B"))["audio"]?.let { it.toString().trim('"') })
        assertFailsWith<IllegalStateException> { hostOptions(jsonObject("""{"host":{"available":true,"audio":{"system_capture":true,"modes":["stereo"]}}}"""), "") }
    }
}
