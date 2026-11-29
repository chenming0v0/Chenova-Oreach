// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.ui.Destination
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PreferencesAndLibraryTest {
    @Test fun firstInstallIsDarkAndExplicitPreferenceSurvivesReload() {
        val secrets = UiTestSecrets()
        val preferences = ThemePreferences(secrets)
        assertEquals(ThemeMode.Dark, preferences.load())
        preferences.save(ThemeMode.Light)
        assertEquals(ThemeMode.Light, ThemePreferences(secrets).load())
        preferences.save(ThemeMode.System)
        assertEquals(ThemeMode.System, ThemePreferences(secrets).load())
    }
    @Test fun navigationHasTheRequiredOrder() {
        assertEquals(listOf("我的设备", "远程协助", "服务器", "我的"), Destination.entries.map { it.label })
    }
    @Test fun favoritesAndRealConnectionHistoryPersistWithoutCredentials() = runTest {
        val secrets = UiTestSecrets()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val library = DeviceLibrary(secrets, this, dispatcher)
        library.load(); advanceUntilIdle()
        library.toggleFavorite(SavedDevice("peer", "家里电脑", "server-a")); advanceUntilIdle()
        library.connected("peer", 1_000); advanceUntilIdle()
        val restored = DeviceLibrary(secrets, this, dispatcher)
        restored.load(); advanceUntilIdle()
        assertEquals(2, restored.state.value.devices.size)
        assertTrue(restored.state.value.devices.first { it.profileId == "server-a" }.favorite)
        assertEquals(1_000L, restored.state.value.devices.first { it.profileId == null }.lastConnectedAt)
        assertFalse(secrets.values.values.any { "ornova://" in it || "password" in it || "token" in it })
        restored.toggleFavorite(SavedDevice("peer", "家里电脑", "server-a")); advanceUntilIdle()
        assertFalse(restored.state.value.devices.first { it.profileId == "server-a" }.favorite)
    }
}
