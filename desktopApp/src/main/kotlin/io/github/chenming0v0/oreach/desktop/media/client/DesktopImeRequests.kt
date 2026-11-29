// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import java.awt.Canvas
import java.awt.Rectangle
import java.awt.font.TextHitInfo
import java.awt.im.InputMethodRequests
import java.text.AttributedCharacterIterator
import java.text.AttributedString

/** 本地 Canvas 没有文档存储；只为 IME 提供候选框位置，提交内容发送到远端。 */
internal class DesktopImeRequests(private val canvas: Canvas) : InputMethodRequests {
    override fun getTextLocation(offset: TextHitInfo?): Rectangle {
        val point = canvas.locationOnScreen
        return Rectangle(point.x + canvas.width / 2, point.y + canvas.height / 2, 1, 20)
    }
    override fun getLocationOffset(x: Int, y: Int): TextHitInfo? = null
    override fun getInsertPositionOffset(): Int = 0
    override fun getCommittedTextLength(): Int = 0
    override fun getCommittedText(beginIndex: Int, endIndex: Int, attributes: Array<out AttributedCharacterIterator.Attribute>?): AttributedCharacterIterator {
        require(beginIndex == 0 && endIndex == 0)
        return AttributedString("").iterator
    }
    override fun cancelLatestCommittedText(attributes: Array<out AttributedCharacterIterator.Attribute>?): AttributedCharacterIterator? = null
    override fun getSelectedText(attributes: Array<out AttributedCharacterIterator.Attribute>?): AttributedCharacterIterator = AttributedString("").iterator
}
