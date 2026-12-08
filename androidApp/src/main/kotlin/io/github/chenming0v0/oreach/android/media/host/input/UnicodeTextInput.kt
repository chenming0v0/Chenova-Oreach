// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** 单输入线程上的文本提交；粘贴回调必须等待目标窗口处理完按键。 */
internal class UnicodeTextInput(
    private val setClipboard: (String) -> Unit,
    private val pasteKey: (down: Boolean, downTime: Long) -> Unit,
    private val clock: () -> Long,
) {
    private var pasteDownTime: Long? = null

    fun submit(bytes: ByteArray) {
        val text = decode(bytes)
        release()
        setClipboard(text)
        val downTime = clock()
        pasteDownTime = downTime
        try { pasteKey(true, downTime) } finally { release() }
    }

    /** UP 被拒绝时保留状态，交由会话释放再次尝试。 */
    fun release() {
        val downTime = pasteDownTime ?: return
        pasteKey(false, downTime)
        pasteDownTime = null
    }

    companion object {
        // 与 engine/host/android/native/input_android.cpp 的协议入口上限一致。
        const val MAX_BYTES = 1024

        fun decode(bytes: ByteArray): String {
            require(bytes.size in 1..MAX_BYTES) { "文本必须是 1 到 1024 字节的 UTF-8" }
            return try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            } catch (error: CharacterCodingException) {
                throw IllegalArgumentException("文本不是完整有效的 UTF-8", error)
            }
        }
    }
}
