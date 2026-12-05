// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class SessionDisplaySwitchTest {
    @Test fun switchingUpdatesGeometryBeforeResumingInputAndKeepsStreamQuality() = runTest {
        val fixture = CurrentStreamControllerFixture()
        fixture.displayList = catalog(superScreen = false)
        var geometry: SessionDisplay? = null
        lateinit var barrier: MediaInputBarrier
        val controller = fixture.controller(onDisplayChanged = { target, display ->
            assertEquals(fixture.target, target)
            assertNull(barrier.capture(target))
            geometry = display
        })
        barrier = requireNotNull(controller.inputBarrier)
        controller.loadDisplays(fixture.target)
        assertEquals("primary", fixture.state.currentStream?.displays?.selectedId)
        fixture.beforeChange = {
            assertEquals("primary", fixture.state.currentStream?.displays?.selectedId)
            assertNull(geometry)
            fixture.displayList = catalog(superScreen = true)
        }
        val result = assertIs<StreamChangeResult.Current>(controller.changeDisplay(fixture.target, SessionDisplays.SuperScreenId))
        assertIs<CurrentStreamChangeResult.Applied>(result.result)
        assertEquals(SessionDisplay("virtual", "虚拟显示器", 1280, 720), geometry)
        assertEquals(SessionDisplays.SuperScreenId, fixture.state.currentStream?.displays?.selectedId)
        assertNotNull(controller.inputBarrier?.capture(fixture.target))
        val change = CurrentStreamControllerFixture.json(fixture.calls.single { it.first == "media.display.change" }.second)
        assertEquals("super_screen", change.getValue("display_id").jsonPrimitive.content)
        assertEquals(fixture.initial.bitrateKbps.toString(), change.getValue("stream").jsonObject.getValue("options").jsonObject.getValue("bitrate_kbps").jsonPrimitive.content)
    }

    @Test fun switchingFromVirtual720pBackToPhysical1080pChangesTheStreamSize() = runTest {
        val fixture = CurrentStreamControllerFixture(listOf(StreamMode(1920, 1080, 30)))
        fixture.displayList = catalog(superScreen = true)
        val controller = fixture.controller()
        controller.loadDisplays(fixture.target)
        fixture.beforeChange = { fixture.displayList = catalog(superScreen = false) }
        val result = assertIs<StreamChangeResult.Current>(controller.changeDisplay(fixture.target, "primary"))
        assertIs<CurrentStreamChangeResult.Applied>(result.result)
        val options = requireNotNull(fixture.state.currentStream?.options)
        assertEquals(1920, options.width)
        assertEquals(1080, options.height)
        assertEquals(8000u, options.bitrateKbps)
    }

    private fun catalog(superScreen: Boolean): String {
        val primary = """{"display_id":"primary","name":"主屏","width":1920,"height":1080}"""
        val active = if (superScreen) """{"display_id":"virtual","name":"虚拟显示器","width":1280,"height":720}""" else primary
        return """{"displays":[$primary],"active_display":$active,"super_screen_available":true,"super_screen_active":$superScreen}"""
    }
}
