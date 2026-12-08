// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import org.junit.Assert.*
import org.junit.Test

class UnicodeTextInputTest {
    @Test fun chineseEmojiCombiningMarksAndWhitespaceStayUnchanged() {
        val value = "中文😀👩🏽‍💻🇨🇳e\u0301\t\n% ' \\\u0000"
        assertEquals(value, UnicodeTextInput.decode(value.toByteArray(Charsets.UTF_8)))
        assertEquals("😀".repeat(256), UnicodeTextInput.decode("😀".repeat(256).toByteArray(Charsets.UTF_8)))
    }

    @Test fun consecutiveSubmissionsFinishPasteBeforeReplacingClipboard() {
        val calls = mutableListOf<String>()
        var clipboard = ""
        var now = 10L
        val input = UnicodeTextInput({ clipboard = it; calls.add("clip:$it") }, { down, time ->
            calls.add("${if (down) "down" else "up"}:$time:$clipboard")
        }, { now++ })
        input.submit("中文".toByteArray(Charsets.UTF_8))
        input.submit("😀".toByteArray(Charsets.UTF_8))
        input.release()
        assertEquals(listOf("clip:中文", "down:10:中文", "up:10:中文", "clip:😀", "down:11:😀", "up:11:😀"), calls)
    }

    @Test fun invalidOrOversizedUtf8NeverTouchesClipboardOrKeyboard() {
        var effects = 0
        val input = UnicodeTextInput({ effects++ }, { _, _ -> effects++ }, { 1L })
        val invalid = listOf(
            byteArrayOf(), ByteArray(UnicodeTextInput.MAX_BYTES + 1),
            byteArrayOf(0xf0.toByte(), 0x9f.toByte(), 0x98.toByte()),
            byteArrayOf(0xc0.toByte(), 0xaf.toByte()),
            byteArrayOf(0xed.toByte(), 0xa0.toByte(), 0x80.toByte()),
        )
        for (bytes in invalid) {
            assertTrue(runCatching { input.submit(bytes) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(0, effects)
    }

    @Test fun rejectedClipboardWriteNeverPastesPreviousClipboard() {
        val keys = mutableListOf<Boolean>()
        val input = UnicodeTextInput({ error("写剪贴板被拒绝") }, { down, _ -> keys.add(down) }, { 1L })
        assertEquals("写剪贴板被拒绝", runCatching { input.submit("中文".toByteArray()) }.exceptionOrNull()?.message)
        input.release()
        assertTrue(keys.isEmpty())
    }

    @Test fun rejectedPasteDownStillAttemptsUp() {
        val keys = mutableListOf<Boolean>()
        val input = UnicodeTextInput({}, { down, _ -> keys.add(down); if (down) error("DOWN 被拒绝") }, { 1L })
        assertEquals("DOWN 被拒绝", runCatching { input.submit("😀".toByteArray()) }.exceptionOrNull()?.message)
        input.release()
        assertEquals(listOf(true, false), keys)
    }

    @Test fun failedPasteUpIsRetriedOnReleaseWithTheOriginalDownTime() {
        val keys = mutableListOf<Pair<Boolean, Long>>()
        var rejectUp = true
        var clipboardWrites = 0
        val input = UnicodeTextInput({ clipboardWrites++ }, { down, time ->
            keys.add(down to time)
            if (!down && rejectUp) { rejectUp = false; error("UP 被拒绝") }
        }, { 42L })
        assertEquals("UP 被拒绝", runCatching { input.submit("中文😀".toByteArray()) }.exceptionOrNull()?.message)
        input.release()
        input.release()
        assertEquals(listOf(true to 42L, false to 42L, false to 42L), keys)
        assertEquals(1, clipboardWrites)
    }
}
