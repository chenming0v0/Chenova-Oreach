// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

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
        assertEquals(StreamPreference(), restarted.streamConfiguration.value.nextPreference)
        assertEquals(expected, restarted.begin(MEDIA_AUTH).preference)
    }

    @Test fun codecPreferencePersistsAndLegacyRecordsDefaultToAutomatic() = runTest {
        val secrets = UiTestSecrets()
        val owner = StreamConfigurationOwner(secrets)
        val pref = StreamPreference(codec = "hevc")
        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveNextStart(pref))
        val reopened = StreamConfigurationOwner(secrets)
        reopened.restorePreferences()
        assertEquals("hevc", reopened.streamConfiguration.value.nextPreference.codec)

        val legacy = UiTestSecrets()
        legacy.write("stream-preference-v1", """{"revision":0,"width":1280,"height":720,"fps":30,"bitrate_kbps":8000,"quality_preset":"高清"}""")
        val oldOwner = StreamConfigurationOwner(legacy)
        oldOwner.restorePreferences()
        assertNull(oldOwner.streamConfiguration.value.nextPreference.codec)
    }

    @Test fun deviceSettingsSurviveRestartAndRespectSourceAndActiveSession() = runTest {
        val secrets = UiTestSecrets()
        secrets.write("stream-preference-v1", """{"revision":3,"width":1280,"height":720,"fps":60,"bitrate_kbps":8000,"quality_preset":"高清"}""")
        val owner = StreamConfigurationOwner(secrets)
        owner.restorePreferences()
        val first = owner.begin(MEDIA_AUTH)
        assertEquals(60, first.preference.fps)
        val other = MEDIA_AUTH.copy(peerDeviceId = "second", sessionId = "other")
        val key = SavedDevice(other.peerDeviceId, "", other.profileId).trustKey
        val custom = first.preference.copy(fps = 90, qualityPreset = null, bitrateKbps = 23000)
        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveDevicePreference(key, custom))
        assertEquals(first.preference, owner.streamConfiguration.value.nextPreference)
        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveNextStart(first.preference.withFps(120)))
        val reopened = StreamConfigurationOwner(secrets)
        reopened.restorePreferences()
        val second = reopened.begin(other)
        assertEquals(custom.copy(revision = 4), second.preference)
        reopened.closed(second.key)
        val differentSource = reopened.begin(other.copy(profileId = "another"))
        assertEquals(first.preference, differentSource.preference)
        reopened.closed(differentSource.key)
        assertEquals(120, reopened.begin(MEDIA_AUTH).preference.fps)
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
