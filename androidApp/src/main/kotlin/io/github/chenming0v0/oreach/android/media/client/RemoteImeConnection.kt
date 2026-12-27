// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection

/** 输入法在本地编辑组合串，选词或结束组合时才提交。切换编辑器后忽略旧连接的回调。 */
internal class RemoteImeConnection(view: View, private val input: ClientInputMapper) : BaseInputConnection(view, true) {
    private var active = true

    fun retire() {
        active = false
        editable?.clear()
    }

    override fun closeConnection() {
        retire()
        super.closeConnection()
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (!active || !input.textMode || text == null) return false
        if (text.isNotEmpty() && !input.text(text)) return false
        editable?.clear()
        return true
    }

    override fun finishComposingText(): Boolean {
        if (!active || !input.textMode) return false
        val composed = editable?.toString().orEmpty()
        if (composed.isNotEmpty() && !input.text(composed)) return false
        editable?.clear()
        return super.finishComposingText()
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (!active || !input.textMode) return false
        if (!editable.isNullOrEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
        return deleteRemote(beforeLength, afterLength)
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        if (!active || !input.textMode) return false
        if (!editable.isNullOrEmpty()) return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        return deleteRemote(beforeLength, afterLength)
    }

    private fun deleteRemote(before: Int, after: Int): Boolean {
        if (before !in 0..32 || after !in 0..32) return false
        repeat(before) { if (!input.imeKey(KeyEvent.KEYCODE_DEL)) return false }
        repeat(after) { if (!input.imeKey(KeyEvent.KEYCODE_FORWARD_DEL)) return false }
        return true
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean =
        active && input.textMode && (input.textKey(event) || input.key(event))
}
