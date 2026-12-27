// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import kotlin.test.*

class RemoteSessionStateTest {
    private val info = RemoteSessionInfo("主机", path = RemotePath("当前线路", "直连", RemoteSource.SERVER),
        fps = 144, bitrateMbps = 500, resolution = "配置分辨率")
    @Test fun statisticsNeverInventMeasurementsFromConfiguration() {
        val lines = remoteStatisticsLines(info, RemoteRuntimeState(elapsedSeconds = 61), RemoteStatistics())
        assertEquals("00:01:01", lines.first())
        assertTrue("帧率：待采集" in lines); assertTrue("丢包：待采集" in lines)
        assertFalse(lines.any { "144" in it || "500" in it || "配置分辨率" in it || "0.0%" in it })
        val measured = remoteStatisticsLines(info, RemoteRuntimeState(), RemoteStatistics(47.5f, 12.3f, 28, 0.4f, "1920×1080", "UDP直连"))
        assertTrue("47.5 fps" in measured); assertTrue("12.3 Mbps" in measured)
        assertTrue("28 ms RTT" in measured); assertTrue("0.4% loss" in measured)
    }
    @Test fun settingsRequestDoesNotOptimisticallyRewriteConfirmedState() {
        val values = mutableListOf<Int>()
        val state = RemoteSessionState(info, RemoteSessionActions(stop = {}, setFps = values::add))
        state.setFps(30)
        assertEquals(listOf(30), values); assertEquals(144, state.info.fps)
        state.setBitrate(20)
        assertEquals(500, state.info.bitrateMbps); assertNotNull(state.notice)
    }
    @Test fun nextRouteSelectionKeepsCurrentRouteAndRejectsOffline() {
        val requests = mutableListOf<String>()
        val state = RemoteSessionState(info, RemoteSessionActions(stop = {}, selectNextLine = requests::add))
        val line = RemoteLine("next", "下次线路", "", null, RemoteSource.SERVER)
        state.switchLine(line); state.switchLine(line.copy(id = "offline", offline = true))
        assertEquals(listOf("next"), requests); assertEquals("当前线路", state.info.path.name)
    }
    @Test fun phoneKeyboardRoutesDirectImeAndKeyPanelsExclusively() {
        val actions = RemoteSessionActions(stop = {}, input = {}, directImeAvailable = true, submitTypedText = { _, _ -> })
        val state = RemoteSessionState(info, actions, RemoteRuntimeState(active = true, watchOnly = false))
        state.openPanel(RemotePanelPage.PERIPH)
        state.openPhoneKeyboard()
        assertFalse(state.panelOpen)
        assertEquals(listOf(RemoteKeyboardTab.IME, RemoteKeyboardTab.SHORTCUTS, RemoteKeyboardTab.PC), state.phoneKeyboardTabs)
        assertEquals(RemoteKeyboardTab.IME, state.keyboardTab)
        fun options() = remoteSurfaceOptions(state, focused = true, keyboardPanelOpen = true)
        assertTrue(options().textInput)
        assertTrue(options().nativePointerEnabled)
        assertFalse(options().nativeKeyboardEnabled)
        assertFalse(remoteSurfaceOptions(state, focused = false, keyboardPanelOpen = true).nativePointerEnabled)
        assertFalse(remoteSurfaceOptions(state, focused = true, keyboardPanelOpen = true, blocked = true).nativePointerEnabled)
        assertFalse(remoteSurfaceOptions(state, focused = true, keyboardPanelOpen = true, pointerCaptureRequested = true).pointerCaptureRequested)
        val request = options().imeShowRequest
        state.openPhoneKeyboard(RemoteKeyboardTab.IME)
        assertTrue(options().imeShowRequest > request)
        assertFalse(remoteSurfaceOptions(state, focused = true, blocked = true).textInput)
        assertFalse(options().forPresentation(RemoteRuntimeState(pictureInPicture = true)).textInput)
        for (tab in listOf(RemoteKeyboardTab.SHORTCUTS, RemoteKeyboardTab.PC)) {
            state.openPhoneKeyboard(tab)
            assertTrue(options().nativePointerEnabled)
            assertFalse(options().nativeKeyboardEnabled)
            assertFalse(options().textInput)
        }
        state.selectTouchMode(TouchMode.TOUCH)
        assertFalse(options().nativePointerEnabled)
    }

    @Test fun keyboardEntryFollowsHostCapabilitiesAndWatchPermission() {
        val rawOnly = RemoteSessionActions(stop = {}, input = {}, textAvailable = false, directImeAvailable = true)
        val state = RemoteSessionState(info, rawOnly, RemoteRuntimeState(active = true, watchOnly = false))
        state.openPhoneKeyboard()
        assertEquals(RemoteKeyboardTab.PC, state.keyboardTab)
        assertTrue(remoteSurfaceOptions(state, true, pointerOwnedByKeymap = true).nativeKeyboardEnabled)
        val names = listOf("USB Keyboard")
        state.update(info, state.runtime.copy(watchOnly = true, physicalKeyboardNames = names), RemoteStatistics())
        state.openPanel(RemotePanelPage.PERIPH)
        state.openPhoneKeyboard()
        assertNull(state.keyboardTab)
        assertEquals(names, state.runtime.physicalKeyboardNames)
        assertFalse(remoteSurfaceOptions(state, true).nativeKeyboardEnabled)
        val textOnly = rawOnly.copy(keyboardAvailable = false, textAvailable = true, submitTypedText = { _, _ -> })
        state.update(info, state.runtime.copy(watchOnly = false), RemoteStatistics(), textOnly)
        state.openPhoneKeyboard()
        assertEquals(RemoteKeyboardTab.IME, state.keyboardTab)
        assertEquals(listOf(RemoteKeyboardTab.IME), state.phoneKeyboardTabs)
    }

    @Test fun imeDraftClearsOnlyAfterAcceptanceWithoutOverwritingNewTyping() {
        val delivered = mutableListOf<String>()
        var confirm: ((Boolean) -> Unit)? = null
        var rejected = 0
        val actions = RemoteSessionActions(stop = {}, submitTypedText = { text, result -> delivered += text; confirm = result })
        val state = RemoteSessionState(info, actions, RemoteRuntimeState(active = true, watchOnly = false))
        state.editImeDraft("待发送")
        val onReject = { rejected++; Unit }
        state.sendImeDraft(onReject)
        state.sendImeDraft(onReject)
        assertEquals(listOf("待发送"), delivered)
        assertTrue(state.imeSending)
        requireNotNull(confirm).invoke(false)
        assertEquals("待发送", state.imeDraft)
        assertFalse(state.imeSending)
        assertEquals(1, rejected)

        state.sendImeDraft(onReject)
        state.editImeDraft("改写中的草稿")
        state.editImeDraft("待发送")
        requireNotNull(confirm).invoke(true)
        assertEquals("待发送", state.imeDraft)
        state.editImeDraft("新草稿")
        state.sendImeDraft(onReject)
        requireNotNull(confirm).invoke(true)
        assertEquals("", state.imeDraft)
        assertEquals(listOf("待发送", "待发送", "新草稿"), delivered)
    }
    @Test fun stopRequestsOwnerCleanupAndRetainsSessionUntilConfirmation() {
        var stopped = 0
        val state = RemoteSessionState(info, RemoteSessionActions(stop = { stopped++ }), RemoteRuntimeState(active = true, watchOnly = false))
        state.requestStop(); state.requestStop()
        assertEquals(1, stopped); assertTrue(state.stopRequested); assertFalse(state.canControl)
        assertFalse(state.runtime.ended); assertEquals(info, state.info)
        state.update(info, state.runtime.copy(ended = true, active = false), RemoteStatistics())
        assertTrue(state.runtime.ended)
    }
    @Test fun surfaceGateHandlesWatchEditFocusMinimizeWithoutChangingContentIdentity() {
        val state = RemoteSessionState(info, RemoteSessionActions(stop = {}, pinchZoomAvailable = true),
            RemoteRuntimeState(active = true, watchOnly = false))
        assertTrue(remoteSurfaceOptions(state, true).nativePointerEnabled)
        assertFalse(remoteSurfaceOptions(state, false).nativePointerEnabled)
        assertFalse(remoteSurfaceOptions(state, true, blocked = true).nativePointerEnabled)
        assertFalse(remoteSurfaceOptions(state, true, pointerOwnedByKeymap = true).nativePointerEnabled)
        state.selectTouchMode(TouchMode.TOUCH)
        assertFalse(remoteSurfaceOptions(state, true).pinchZoom)
        state.selectTouchMode(TouchMode.POINTER)
        val active = remoteSurfaceOptions(state, true, pointerCaptureRequested = true)
        assertTrue(active.pinchZoom)
        assertTrue(active.pointerCaptureRequested)
        assertFalse(active.tabletMode)
        assertFalse(remoteSurfaceOptions(state, false, pointerCaptureRequested = true).pointerCaptureRequested)
        assertFalse(remoteSurfaceOptions(state, true, blocked = true, pointerCaptureRequested = true).pointerCaptureRequested)
        state.update(info, state.runtime.copy(watchOnly = true), RemoteStatistics())
        assertFalse(remoteSurfaceOptions(state, true).nativePointerEnabled)
        assertTrue(remoteSurfaceOptions(state, true).pinchZoom)
        assertFalse(remoteSurfaceOptions(state, true, pointerCaptureRequested = true).pointerCaptureRequested)
        state.update(info, state.runtime.copy(watchOnly = false, minimized = true), RemoteStatistics())
        assertFalse(remoteSurfaceOptions(state, true).nativePointerEnabled)
        assertFalse(remoteSurfaceOptions(state, true).pinchZoom)
        assertEquals(info, state.info)
    }
    @Test fun watchRequestClosesGateBeforeHostAcknowledges() {
        val requested = mutableListOf<Boolean>()
        val state = RemoteSessionState(info, RemoteSessionActions(stop = {}, setInputEnabled = requested::add), RemoteRuntimeState(active = true, watchOnly = false))
        state.toggleWatch()
        assertFalse(state.canControl); assertEquals(listOf(false), requested)
        state.update(info, state.runtime.copy(watchOnly = true), RemoteStatistics())
        state.toggleWatch()
        assertFalse(state.canControl)
        state.update(info, state.runtime.copy(watchOnly = false), RemoteStatistics())
        assertTrue(state.canControl)
    }
    @Test fun desktopInputWiringPreferencesReachSurfaceOptions() {
        val state = RemoteSessionState(info, RemoteSessionActions(stop = {}), RemoteRuntimeState(active = true, watchOnly = false))
        assertTrue(remoteSurfaceOptions(state, true).systemKeys)
        assertFalse(remoteSurfaceOptions(state, true).relativeMouse)
        assertFalse(remoteSurfaceOptions(state, true).textMode)
        state.relativeMouse = true; state.textMode = true; state.systemKeys = false
        val options = remoteSurfaceOptions(state, true)
        assertTrue(options.relativeMouse); assertTrue(options.textMode); assertFalse(options.systemKeys)
        val suspended = options.forPresentation(RemoteRuntimeState(inputSuspended = true))
        assertFalse(suspended.relativeMouse); assertFalse(suspended.textMode); assertFalse(suspended.systemKeys)
    }
    @Test fun logarithmicBitrateKeepsPrototypeEndpointsAndUsefulMiddleRange() {
        assertEquals(2, remoteBitrateFromPosition(0f)); assertEquals(500, remoteBitrateFromPosition(100f))
        assertEquals(32, remoteBitrateFromPosition(remoteBitratePosition(32f)))
        val values = (0..1000).map { remoteBitrateFromPosition(it / 10f) }
        assertTrue(values.zipWithNext().all { (a, b) -> a <= b })
    }
}
