// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PreconnectStreamCapabilityTest {
    private fun known() = UiSnapshot(media = MediaUiState(authorization = PRECONNECT_AUTH,
        streamConfiguration = StreamConfigurationState(
            attempt = StreamAttemptKey(PRECONNECT_AUTH.sessionId, PRECONNECT_AUTH.generation, 1),
            phase = StreamConfigurationPhase.Failed, capability = preconnectTestCapability(30).copy(maxBitrateKbps = 10000))))

    @Test fun onlyCurrentAttemptRestrictsExactTuplesAndBudgetOnBothPlatforms() = runTest {
        for (desktop in listOf(false, true)) {
            val actions = PreconnectTestActions().apply { state.value = known() }
            val binding = PreconnectTestBinding(this, desktop, actions)
            val failed = binding.editor(failed = true)
            assertEquals(listOf(30), failed.fpsChoices().filter { it.enabled }.map { it.value })
            assertFalse(failed.qualityChoices().single { it.value == "超清" }.enabled)
            failed.saveFps(120); failed.saveQuality("超清"); failed.saveBitrate(14)
            runCurrent(); assertTrue(actions.calls.isEmpty()); assertNotNull(failed.error)
            val nextConnection = binding.editor()
            assertNull(nextConnection.capability)
            assertTrue(nextConnection.fpsChoices().all { it.enabled })
            assertTrue(nextConnection.qualityChoices().single { it.value == "超清" }.enabled)
        }
    }

    @Test fun changingDeviceOrProfileNeverReusesPreviousHostEvidence() = runTest {
        for (desktop in listOf(false, true)) {
            val actions = PreconnectTestActions().apply { state.value = known() }
            val binding = PreconnectTestBinding(this, desktop, actions)
            for (target in listOf(PRECONNECT_DEVICE.copy(id = "other"), PRECONNECT_DEVICE.copy(profileId = "profile-b"))) {
                val editor = binding.editor(target, failed = true)
                assertNull(editor.capability)
                assertEquals(StreamPreference(), editor.preference)
                assertTrue(editor.fpsChoices().all { it.enabled })
            }
            val oldEditor = binding.editor(failed = true)
            actions.state.value = known().copy(media = known().media.copy(authorization = PRECONNECT_AUTH.copy(peerDeviceId = "other")))
            binding.update()
            assertNull(oldEditor.capability)
        }
    }

    @Test fun staleSessionGenerationRoleAndClosedAttemptCannotSupplyCapability() {
        val source = known()
        val config = source.media.streamConfiguration
        val wrongAuth = listOf(PRECONNECT_AUTH.copy(sessionId = "next"), PRECONNECT_AUTH.copy(generation = 2u),
            PRECONNECT_AUTH.copy(role = MediaRole.Host), null)
        wrongAuth.forEach { auth ->
            assertNull(preconnectCapability(source.copy(media = source.media.copy(authorization = auth)), PRECONNECT_DEVICE, true))
        }
        assertNull(preconnectCapability(source.copy(media = source.media.copy(streamConfiguration = config.copy(
            phase = StreamConfigurationPhase.Closed))), PRECONNECT_DEVICE, true))
        assertNull(preconnectCapability(source.copy(media = source.media.copy(streamConfiguration = config.copy(
            attempt = config.attempt?.copy(target = MediaTarget(7u, 1u))))), PRECONNECT_DEVICE, true))
        assertNull(preconnectCapability(source, PRECONNECT_DEVICE, false))
    }

    @Test fun differentRoleTuplesAndExplicitRejectionCannotEnableHighRate() = runTest {
        val source = known()
        val mixed = preconnectTestCapability(30, 120).let { cap -> cap.copy(modes = cap.modes.map {
            if (it.role == MediaRole.Client && it.mode.fps == 120) it.copy(mode = StreamMode(1920, 1080, 120)) else it
        }) }
        val actions = PreconnectTestActions().apply { state.value = source.copy(media = source.media.copy(
            streamConfiguration = source.media.streamConfiguration.copy(capability = mixed))) }
        val binding = PreconnectTestBinding(this, false, actions)
        val editor = binding.editor(failed = true)
        assertFalse(editor.fpsChoices().single { it.value == 120 }.enabled)
        val rejected = preconnectTestCapability(30, 120).let { cap -> cap.copy(modes = cap.modes.map {
            if (it.role == MediaRole.Client && it.mode.fps == 120) it.copy(unsupportedReason = "解码器拒绝") else it
        }) }
        actions.state.value = source.copy(media = source.media.copy(streamConfiguration = source.media.streamConfiguration.copy(capability = rejected)))
        binding.update()
        assertFalse(editor.fpsChoices().single { it.value == 120 }.enabled)
    }

    @Test fun tailnetCapabilityUsesTailnetIdentityAndEmptyOfferRemainsPreference() {
        val source = known()
        val tailnet = PRECONNECT_DEVICE.copy(profileId = TAILSCALE_IDENTITY)
        val state = source.copy(media = source.media.copy(authorization = PRECONNECT_AUTH.copy(source = MediaAuthorizationSource.Tailscale, profileId = "")))
        assertNotNull(preconnectCapability(state, tailnet, true))
        assertNull(preconnectCapability(state, PRECONNECT_DEVICE, true))
        val waiting = source.copy(media = source.media.copy(streamConfiguration = source.media.streamConfiguration.copy(
            capability = StreamConfigurationCapability(canConfigureNextStart = true))))
        assertNull(preconnectCapability(waiting, PRECONNECT_DEVICE, true))
    }
}
