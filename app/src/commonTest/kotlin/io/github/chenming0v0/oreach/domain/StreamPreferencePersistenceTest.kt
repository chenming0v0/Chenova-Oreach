// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class StreamPreferencePersistenceTest {
    @Test fun coldStartUsesSavedFrameRateAndCustomBitrateForFirstConnection() = runTest {
        val secrets = UiTestSecrets()
        val owner = StreamConfigurationOwner(secrets)
        val original = owner.begin(MEDIA_AUTH)
        val highFps = original.preference.withFps(144)
        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveNextStart(highFps))
        val custom = owner.streamConfiguration.value.nextPreference.copy(bitrateKbps = 80_000, qualityPreset = null)
        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveNextStart(custom))
        assertEquals(StreamPreference(), owner.streamConfiguration.value.submittedPreference)

        val restarted = StreamConfigurationOwner(secrets)
        restarted.restorePreferences()
        val expected = custom.copy(revision = 2)
        assertEquals(expected, restarted.streamConfiguration.value.nextPreference)
        assertEquals(expected, restarted.begin(MEDIA_AUTH).preference)
    }

    @Test fun editBeforeStartupLoadCannotOverwriteSavedPresetAndResetSurvivesRestart() = runTest {
        val secrets = UiTestSecrets()
        val preset = StreamPreference(fps = 144, bitrateKbps = 30_000, qualityPreset = "原画")
        val first = StreamConfigurationOwner(secrets)
        assertIs<StreamChangeResult.SavedForNextStart>(first.saveNextStart(preset))

        val restarted = StreamConfigurationOwner(secrets)
        assertIs<StreamChangeResult.Failed>(restarted.saveNextStart(StreamPreference(fps = 60)))
        assertEquals(preset.copy(revision = 1), restarted.streamConfiguration.value.nextPreference)
        assertIs<StreamChangeResult.SavedForNextStart>(restarted.saveNextStart(StreamPreference(revision = 1)))
        val afterReset = StreamConfigurationOwner(secrets)
        afterReset.restorePreferences()
        assertEquals(StreamPreference(revision = 2), afterReset.begin(MEDIA_AUTH).preference)
    }

    @Test fun failedWriteKeepsLastSavedValueAndAllowsRetry() = runTest {
        val secrets = UiTestSecrets()
        var rejectWrites = false
        val store = object : SecretStore by secrets {
            override fun write(key: String, value: String) {
                check(!rejectWrites)
                secrets.write(key, value)
            }
        }
        val owner = StreamConfigurationOwner(store)
        val initial = StreamPreference(fps = 144)
        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveNextStart(initial))
        val saved = initial.copy(revision = 1)
        val edit = saved.copy(bitrateKbps = 80_000, qualityPreset = null)
        rejectWrites = true
        assertIs<StreamChangeResult.Failed>(owner.saveNextStart(edit))
        assertEquals(saved, owner.streamConfiguration.value.nextPreference)
        val restarted = StreamConfigurationOwner(store)
        restarted.restorePreferences()
        assertEquals(saved, restarted.streamConfiguration.value.nextPreference)
        rejectWrites = false
        assertIs<StreamChangeResult.SavedForNextStart>(restarted.saveNextStart(edit))
    }
}
