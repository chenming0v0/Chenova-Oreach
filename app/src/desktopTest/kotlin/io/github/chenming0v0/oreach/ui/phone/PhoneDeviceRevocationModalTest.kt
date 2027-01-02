// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PhoneDeviceRevocationModalTest {
    @get:Rule val compose = createComposeRule()

    private val officialProfile = ServerProfile("official", "官方服务器", "https://official.example", source = IdentitySource.Official)
    private val localId = "11".repeat(32)
    private val onlineId = "22".repeat(32)
    private val offlineId = "33".repeat(32)
    private val tsNodeId = "node-ts-only"

    private fun testSnapshot() = UiSnapshot(
        nowMillis = 1_000_000,
        account = AccountState(
            loaded = true,
            now = 1000,
            profiles = listOf(officialProfile),
            identities = listOf(LoginIdentity(officialProfile.id, IdentitySource.Official, "官方", "alice", "acct-1", 10, 2000)),
            controls = mapOf(
                officialProfile.id to ControlProfile(
                    officialProfile.id, IdentitySource.Official, officialProfile.url,
                    "inst-1", "acct-1", localId, true, 2000, 1100, 1100, 1100, emptyList(),
                ),
            ),
            servers = mapOf(
                officialProfile.id to ServerSnapshot(
                    devicesSupported = true,
                    devices = listOf(
                        RemoteDevice(officialProfile.id, localId, "24117RK2CC", "android", true, true, 2000),
                        RemoteDevice(officialProfile.id, onlineId, "HEI1491", "windows", true, true, 2000),
                        RemoteDevice(officialProfile.id, offlineId, "HEI1491", "windows", false, false, 900),
                    ),
                ),
            ),
        ),
        tailscale = TailscaleState(
            loggedIn = true,
            peers = listOf(
                TailscalePeer(
                    id = tsNodeId,
                    name = "oreach-windows",
                    addresses = listOf("100.64.0.9"),
                    online = true,
                    path = "relay",
                    latency = null,
                    targetIp = "100.64.0.9",
                ),
            ),
        ),
    )

    private fun fakeActions(snapshot: UiSnapshot) = object : UiActions {
        override val state = MutableStateFlow(snapshot)
        override suspend fun dispatch(action: UiAction): UiResult = UiResult.Completed("ok")
    }

    private fun renderModal(key: String): PhoneUiState {
        lateinit var uiState: PhoneUiState
        val snap = testSnapshot()
        val actions = fakeActions(snap)
        compose.setContent {
            val scope = rememberCoroutineScope()
            uiState = androidx.compose.runtime.remember {
                PhoneUiState(scope, actions).apply {
                    applySnapshot(snap)
                    push(PhoneModal.DeviceInfo(key))
                }
            }
            val modal = uiState.top() as? PhoneModal.DeviceInfo ?: return@setContent
            OreachTheme(dark = true) {
                CompositionLocalProvider(LocalPhoneModal provides PhoneModalContext(uiState, modal)) {
                    Box(Modifier.size(390.dp, 844.dp)) {
                        DeviceInfoModal(uiState, modal)
                    }
                }
            }
        }
        return uiState
    }

    @Test fun offlineOfficialDeviceShowsDeleteAndOpensRevokeModal() {
        val key = SavedDevice(offlineId, "HEI1491", officialProfile.id).trustKey
        val uiState = renderModal(key)
        compose.onNodeWithText("删除设备").assertIsDisplayed().assertIsEnabled().performClick()
        val top = uiState.top()
        assertTrue(top is PhoneModal.RevokeDevice)
        val revoke = top as PhoneModal.RevokeDevice
        assertEquals(offlineId, revoke.target.deviceId)
        assertEquals(officialProfile.id, revoke.target.profile.id)
    }

    @Test fun onlineOfficialDeviceShowsDeleteButton() {
        val key = SavedDevice(onlineId, "HEI1491", officialProfile.id).trustKey
        renderModal(key)
        compose.onNodeWithText("删除设备").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun localDeviceHidesDeleteButton() {
        val key = SavedDevice(localId, "24117RK2CC", officialProfile.id).trustKey
        renderModal(key)
        compose.onAllNodesWithText("删除设备").assertCountEquals(0)
    }

    @Test fun tailscaleOnlyNodeHidesDeleteButton() {
        val key = SavedDevice(tsNodeId, "oreach-windows", TAILSCALE_IDENTITY).trustKey
        renderModal(key)
        compose.onAllNodesWithText("删除设备").assertCountEquals(0)
    }
}
