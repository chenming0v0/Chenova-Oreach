// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.RectF
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClientInputMapperTest {
    @Test fun letterboxMouseFallbackFocusAndIme() {
        val batches = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batches.add(JSONObject(it)) }
        mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
        mapper.geometry(RectF(100f, 50f, 900f, 500f), 1280, 720)
        mapper.session(7, 3, true); mapper.focus(true)
        val touch = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 500f, 275f, 0)
        try { assertTrue(mapper.motion(touch)) } finally { touch.recycle() }
        val events = batches.last().getJSONArray("events")
        assertEquals("mouse_absolute", events.getJSONObject(0).getString("kind"))
        assertEquals(0.5, events.getJSONObject(0).getDouble("x"), 0.0001)
        assertEquals(0.5, events.getJSONObject(0).getDouble("y"), 0.0001)
        assertEquals("mouse_button", events.getJSONObject(1).getString("kind"))
        mapper.focus(false)
        assertEquals("release_all", batches.last().getJSONArray("events").getJSONObject(0).getString("kind"))
        val count = batches.size; assertFalse(mapper.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertEquals(count, batches.size)
        mapper.focus(true); mapper.textMode = true
        assertFalse(mapper.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertTrue(mapper.text("云端输入🙂"))
        assertEquals("utf8_text", batches.last().getJSONArray("events").getJSONObject(0).getString("kind"))
    }
}
