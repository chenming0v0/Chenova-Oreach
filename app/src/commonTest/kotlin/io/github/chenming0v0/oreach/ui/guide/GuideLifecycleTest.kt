// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.guide

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class GuideLifecycleTest {
    private class Secrets : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
    private class Actions : UiActions {
        override val state = MutableStateFlow(UiSnapshot())
        val calls = mutableListOf<UiAction>()
        override suspend fun dispatch(action: UiAction): UiResult {
            calls += action
            return UiResult.Accepted()
        }
    }

    @Test fun desktopRecreationKeepsSeenPagesAndReplayClearsPersistedState() {
        val secrets = Secrets()
        val first = DesktopModel(guideSeenStore = SecretGuideSeenStore(secrets))
        first.guideRegistry.markSeen(listOf(GuideScreen.WELCOME, GuideScreen.SERVERS))
        val reopened = DesktopModel(guideSeenStore = SecretGuideSeenStore(secrets))
        assertTrue(reopened.guideRegistry.isSeen(GuideScreen.WELCOME))
        assertTrue(reopened.guideRegistry.isSeen(GuideScreen.SERVERS))
        assertFalse(reopened.guideRegistry.isSeen(GuideScreen.DEVICE))
        replayGuides(reopened.guideRegistry)
        assertTrue(DesktopModel(guideSeenStore = SecretGuideSeenStore(secrets)).guideRegistry.allSeen().isEmpty())
    }

    @Test fun guideRouteDoesNotStartDiscoveryOrStopTheSession() = runTest {
        val actions = Actions()
        val model = DesktopModel(this, actions)
        val target = SavedDevice("device", "电脑", "profile")
        model.applySnapshot(UiSnapshot(connection = actions.state.value.connection.copy(selectedDevice = target)))
        model.view = DesktopView.Device(target.trustKey)
        model.guideScenes.apply(GuideScene.PICK_ROUTE)
        assertIs<ConnectRouteModal>(model.modals.single())
        assertTrue(model.guideScenes.available)
        model.guideScenes.close()
        runCurrent()
        assertTrue(model.modals.isEmpty())
        assertTrue(actions.calls.isEmpty())
    }

    @Test fun userDialogSurvivesGuideCleanup() {
        val model = DesktopModel()
        model.guideScenes.apply(GuideScene.LOGIN)
        val guideDialog = model.modals.single()
        val userDialog = LoginOfficialModal("alice", "password")
        model.openModal(userDialog)
        assertFalse(model.guideScenes.available)
        model.guideScenes.close()
        assertEquals(listOf(userDialog), model.modals.toList())
        assertFalse(guideDialog.visible)
        assertEquals("password", userDialog.password)
    }

    @Test fun aNewPopoverWithTheSameValueBelongsToTheUser() {
        val model = DesktopModel()
        model.guideScenes.apply(GuideScene.CONTROL_CENTER)
        val userPopover = DesktopPopover(DesktopPopoverKind.ControlCenter)
        model.popover = userPopover
        // Compose 结构相等策略可能复用旧实例；实际业务菜单切换先关闭再打开。
        model.popover = null
        model.popover = userPopover
        assertFalse(model.guideScenes.available)
        model.guideScenes.close()
        assertSame(userPopover, model.popover)
    }

    @Test fun phoneUserDialogSurvivesGuideCleanup() = runTest {
        val state = PhoneUiState(this)
        val scenes = PhoneGuideScenes(state)
        scenes.apply(GuideScene.LOGIN)
        val userDialog = PhoneModal.Account()
        state.modals.add(userDialog)
        assertFalse(scenes.ownsTop)
        scenes.close()
        assertEquals(listOf(userDialog), state.modals.toList())
    }
}
