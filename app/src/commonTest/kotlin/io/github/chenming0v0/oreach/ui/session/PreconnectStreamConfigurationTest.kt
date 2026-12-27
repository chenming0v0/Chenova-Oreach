// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PreconnectStreamConfigurationTest {
    @Test fun bothPlatformsSaveBeforeFirstFrameWithSameActionAndBudgetConversion() = runTest {
        val requests = listOf(false, true).map { desktop ->
            val actions = PreconnectTestActions()
            val editor = PreconnectTestBinding(this, desktop, actions).editor()
            assertFalse(actions.state.value.media.canPresent)
            assertNull(editor.capability)
            assertEquals(StreamPreference(), editor.preference)
            assertEquals(listOf(30, 60, 90, 120, 144), editor.fpsChoices().filter { it.enabled }.map { it.value })
            editor.saveFps(120); runCurrent()
            editor.saveQuality("超清"); runCurrent()
            editor.saveBitrate(9); runCurrent()
            assertEquals(9000, editor.preference.bitrateKbps)
            assertNull(editor.preference.qualityPreset)
            assertNull(actions.owner.streamConfiguration.value.submittedPreference)
            assertNull(actions.owner.streamConfiguration.value.confirmed)
            actions.calls.map { assertIs<UiAction.SaveNextStreamConfiguration>(it).value }
        }
        assertEquals(requests[0], requests[1])
        assertEquals(listOf(0L, 1L, 2L), requests[0].map { it.revision })
        assertEquals(listOf(8000, 14000, 9000), requests[0].map { it.bitrateKbps })
    }

    @Test fun rejectionRecoveryOnlySavesDefaultsAndNextExplicitStartFreezesThem() = runTest {
        for (desktop in listOf(false, true)) {
            val actions = PreconnectTestActions()
            actions.owner.saveNextStart(StreamPreference(fps = 120, bitrateKbps = 14000, qualityPreset = "超清"))
            val attempt = actions.owner.begin(PRECONNECT_AUTH)
            actions.owner.capabilities(attempt.key, preconnectTestCapability(30))
            actions.owner.failed(attempt.key, "当前主机只支持30帧")
            actions.state.value = actions.state.value.copy(media = MediaUiState(authorization = PRECONNECT_AUTH,
                notice = Notice("unsupported", "当前主机只支持30帧")))
            actions.publish()
            val binding = PreconnectTestBinding(this, desktop, actions)
            val editor = binding.editor(failed = true)
            assertNotNull(editor.capability)
            assertFalse(editor.fpsChoices().single { it.value == 120 }.enabled)
            editor.restoreDefaults(); runCurrent()
            val config = actions.owner.streamConfiguration.value
            assertEquals(StreamPreference(revision = 2), editor.preference)
            assertEquals(attempt.preference, config.submittedPreference)
            assertEquals(attempt.key, config.attempt)
            assertEquals(StreamConfigurationPhase.Failed, config.phase)
            assertEquals(PRECONNECT_AUTH, actions.state.value.media.authorization)
            assertNull(config.confirmed)
            assertIs<UiAction.SaveNextStreamConfiguration>(actions.calls.single())
            assertEquals("已保存，供下次连接使用", editor.message)
            assertTrue(actions.owner.closed(attempt.key))
            val next = actions.owner.begin(PRECONNECT_AUTH.copy(sessionId = "next", generation = 2u))
            assertEquals(StreamPreference(revision = 2), next.preference)
            assertNull(StreamConfigurationPolicy.validateForStart(next.preference, preconnectTestCapability(30)))
            assertEquals(30L, parseObject(StreamConfigurationPolicy.options(next.preference, false)).integer("fps"))
            assertEquals(8000L, parseObject(StreamConfigurationPolicy.options(next.preference, false)).integer("bitrate_kbps"))
        }
    }

    @Test fun pendingSaveDoesNotInventSelectionAndRepeatedClickDoesNotSubmitTwice() = runTest {
        for (desktop in listOf(false, true)) {
            val gate = CompletableDeferred<Unit>()
            val actions = PreconnectTestActions().apply { beforeSave = { gate.await() } }
            val editor = PreconnectTestBinding(this, desktop, actions).editor()
            editor.saveFps(120); runCurrent()
            assertTrue(editor.busy); assertFalse(editor.canEdit)
            assertEquals(30, editor.preference.fps); assertNull(editor.message)
            editor.restoreDefaults(); runCurrent()
            assertEquals(1, actions.calls.size)
            gate.complete(Unit); runCurrent()
            assertFalse(editor.busy); assertEquals(120, editor.preference.fps)
            assertEquals("已保存，供下次连接使用", editor.message)
        }
    }

    @Test fun revisionConflictShowsRealErrorAndRequiresAnotherExplicitChoice() = runTest {
        for (desktop in listOf(false, true)) {
            val gate = CompletableDeferred<Unit>()
            val actions = PreconnectTestActions().apply { beforeSave = { gate.await() } }
            val editor = PreconnectTestBinding(this, desktop, actions).editor()
            editor.saveFps(120); runCurrent()
            actions.owner.saveNextStart(StreamPreference(fps = 60))
            gate.complete(Unit); runCurrent()
            assertEquals("配置已更新，请重新选择", editor.error)
            assertNull(editor.message); assertEquals(60, editor.preference.fps)
            assertEquals(1, actions.calls.size)
            editor.reload()
            assertNull(editor.error); assertEquals(60, editor.preference.fps)
            assertEquals(1, actions.calls.size)
            editor.saveFps(90); runCurrent()
            assertEquals(1L, assertIs<UiAction.SaveNextStreamConfiguration>(actions.calls.last()).value.revision)
            assertEquals(90, editor.preference.fps)
        }
    }

    @Test fun failureAndAcceptedResponseDoNotCreateSavedValues() = runTest {
        for (desktop in listOf(false, true)) {
            val actions = PreconnectTestActions().apply { answer = UiResult.Unavailable("保存失败，请重试") }
            val editor = PreconnectTestBinding(this, desktop, actions).editor()
            editor.saveFps(120); runCurrent()
            assertEquals("保存失败，请重试", editor.error); assertNull(editor.message)
            assertEquals(StreamPreference(), editor.preference)
            actions.answer = UiResult.Accepted()
            editor.saveFps(120); runCurrent()
            assertEquals(StreamPreference(), editor.preference)
            assertEquals("保存请求已提交，请重读当前设置确认结果。", editor.message)
            assertNull(editor.error)
        }
    }

    @Test fun originalQualityAndMaximumBudgetSaveWhileOutOfRangeCannotDispatch() = runTest {
        for (desktop in listOf(false, true)) {
            val actions = PreconnectTestActions()
            val editor = PreconnectTestBinding(this, desktop, actions).editor()
            assertTrue(editor.qualityChoices().single { it.value == "原画" }.enabled)
            editor.saveQuality("原画"); runCurrent()
            assertEquals(30000, editor.preference.bitrateKbps)
            for (mbps in listOf(2, 21, 500)) {
                editor.saveBitrate(mbps); runCurrent()
                assertEquals(mbps * 1000, editor.preference.bitrateKbps)
                assertNull(editor.preference.qualityPreset); assertNull(editor.error)
            }
            val saved = editor.preference
            val calls = actions.calls.size
            for (mbps in listOf(1, 501)) {
                editor.saveBitrate(mbps); runCurrent()
                assertEquals(calls, actions.calls.size); assertNotNull(editor.error)
                assertEquals(saved, editor.preference)
            }
        }
    }

    @Test fun savingDuringAnActiveAttemptKeepsSubmittedParametersAndConfirmation() = runTest {
        val actions = PreconnectTestActions()
        val attempt = actions.owner.begin(PRECONNECT_AUTH)
        val mediaTarget = MediaTarget(7u, PRECONNECT_AUTH.generation)
        actions.owner.capabilities(attempt.key, preconnectTestCapability(30, 120))
        actions.owner.submitted(attempt.key, mediaTarget)
        actions.owner.streaming(attempt.key, mediaTarget)
        actions.publish()
        val binding = PreconnectTestBinding(this, true, actions)
        val editor = binding.editor()
        val before = actions.owner.streamConfiguration.value
        editor.saveFps(120); runCurrent()
        val after = actions.owner.streamConfiguration.value
        val saved = before.nextPreference.copy(revision = 1, fps = 120)
        assertEquals(before.copy(nextPreference = saved, devicePreferences = mapOf(PRECONNECT_DEVICE.trustKey to saved)), after)
        assertEquals(30, after.submittedPreference?.fps)
        assertNull(after.confirmed)
        assertIs<UiAction.SaveNextStreamConfiguration>(actions.calls.single())
    }
    @Test fun devicePreferencesSurviveRestartAndRemainIsolated() = runTest {
        val secrets = io.github.chenming0v0.oreach.domain.UiTestSecrets()
        val owner = io.github.chenming0v0.oreach.domain.StreamConfigurationOwner(secrets)
        owner.restorePreferences()
        val a = io.github.chenming0v0.oreach.domain.SavedDevice(MEDIA_AUTH.peerDeviceId, "A", MEDIA_AUTH.profileId).trustKey
        val bDevice = MEDIA_AUTH.copy(peerDeviceId = "peer-b", sessionId = "peer-b")
        val b = io.github.chenming0v0.oreach.domain.SavedDevice(bDevice.peerDeviceId, "B", bDevice.profileId).trustKey
        val preferenceA = io.github.chenming0v0.oreach.domain.StreamPreference(fps = 60, bitrateKbps = 14000, qualityPreset = "超清")
        val preferenceB = io.github.chenming0v0.oreach.domain.StreamPreference(fps = 120, bitrateKbps = 24000, qualityPreset = null)
        assertIs<io.github.chenming0v0.oreach.domain.StreamChangeResult.SavedForNextStart>(owner.saveDevicePreference(a, preferenceA))
        assertIs<io.github.chenming0v0.oreach.domain.StreamChangeResult.SavedForNextStart>(owner.saveDevicePreference(b, preferenceB))
        val restored = io.github.chenming0v0.oreach.domain.StreamConfigurationOwner(secrets)
        restored.restorePreferences()
        assertEquals(preferenceA.copy(revision = 1), restored.streamConfiguration.value.preferenceFor(a))
        assertEquals(preferenceB.copy(revision = 1), restored.streamConfiguration.value.preferenceFor(b))
        assertEquals(io.github.chenming0v0.oreach.domain.StreamPreference(), restored.streamConfiguration.value.preferenceFor("profile-b:peer-a"))
        assertEquals(preferenceA.copy(revision = 1), restored.begin(io.github.chenming0v0.oreach.domain.MEDIA_AUTH.copy(sessionId = "peer-a")).preference)
        restored.closed(requireNotNull(restored.streamConfiguration.value.attempt))
        assertEquals(preferenceB.copy(revision = 1), restored.begin(bDevice).preference)
    }

}
