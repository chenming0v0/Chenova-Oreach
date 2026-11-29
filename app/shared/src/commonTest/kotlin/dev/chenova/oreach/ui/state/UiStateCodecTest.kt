// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.state

import dev.chenova.oreach.ui.model.LoginKind
import kotlin.test.Test
import kotlin.test.assertEquals

class UiStateCodecTest {
    @Test
    fun roundtripsServersAndPreferences() {
        val original = PersistedUiState(
            deviceName = "老辰的桌面",
            preferredLogin = LoginKind.SELF_HOSTED,
            selectedRouteId = "self-home",
            servers = listOf(
                StoredServer("self-home", "老辰的家", "https://home.example", "chenlin", "aabbccdd"),
            ),
            recentDevices = listOf(
                StoredRecentDevice("192.168.1.2", "客厅", "4c8102ef6a77b9c0", 1700000000000),
            ),
        )
        val decoded = UiStateCodec.decode(UiStateCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun brokenJsonFallsBackToDefaults() {
        assertEquals(PersistedUiState(), UiStateCodec.decode("{}"))
    }
}
