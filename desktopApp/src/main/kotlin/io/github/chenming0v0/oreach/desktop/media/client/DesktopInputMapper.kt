// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.client

import io.github.chenming0v0.oreach.domain.InputPauseToken
import io.github.chenming0v0.oreach.domain.MediaInputBarrier
import io.github.chenming0v0.oreach.domain.MediaTarget
import java.awt.Canvas
import java.awt.Cursor
import java.awt.Point
import java.awt.Toolkit
import java.awt.event.*
import java.awt.image.BufferedImage
import java.text.CharacterIterator
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.*
import kotlin.math.min
import kotlin.math.roundToInt

/** send 的实现调用 Engine.request("media.input", json)，并检查整个批次的 accepted_count。 */
class DesktopInputMapper(
    private val canvas: Canvas,
    private val mediaId: ULong,
    private val generation: ULong,
    private val videoWidth: Int,
    private val videoHeight: Int,
    private val send: suspend (String) -> Unit,
    private val onFailure: (Throwable) -> Unit,
    private val isActive: () -> Boolean = { true },
    private val inputBarrier: MediaInputBarrier? = null,
) {
    private val queue = DesktopInputQueue(mediaId, generation, send, onFailure, inputBarrier)
    private val target = MediaTarget(mediaId, generation)
    private var inputToken: InputPauseToken? = null
    private var relative = false
    private var textMode = false
    private var systemKeys = false
    @Volatile private var accepting = true
    @Volatile private var focused = false
    @Volatile private var systemMetaDown = false
    private var composing = false
    private var previous: Pair<Int, Int>? = null
    private var warpTarget: Pair<Int, Int>? = null
    private var robot: java.awt.Robot? = null
    private var highSurrogate: Char? = null
    private val keys = ConcurrentHashMap.newKeySet<Int>()
    private val buttons = ConcurrentHashMap.newKeySet<Int>()
    private val blankCursor: Cursor? = runCatching {
        val image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        Toolkit.getDefaultToolkit().createCustomCursor(image, Point(0, 0), "oreach-hidden-pointer")
    }.getOrNull()
    private val systemHook: WindowsSystemKeyHook? =
        if (System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) {
            WindowsSystemKeyHook(
                active = { accepting && focused && isActive() && inputReady() },
                dispatch = ::injectKey,
            )
        } else null

    init { require(videoWidth in 1..32767 && videoHeight in 1..32767) }
    private fun event(kind: String, fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("kind", kind)
        fields()
    }
    private fun inputReady(): Boolean {
        if (!accepting || !isActive()) return false
        val barrier = inputBarrier ?: return true
        val token = barrier.capture(target)
        if (token != inputToken) {
            keys.clear(); buttons.clear()
            previous = null; warpTarget = null; highSurrogate = null; composing = false
            inputToken = token
        }
        return token != null
    }
    private fun enqueue(value: JsonObject) { if (inputReady()) queue.enqueue(value) }
    fun setRelativeMouse(value: Boolean) {
        if (relative == value) return
        relative = value
        previous = null
        warpTarget = null
        applyCursor()
    }
    fun setTextMode(value: Boolean) {
        if (textMode == value) return
        releaseAll()
        textMode = value
        canvas.enableInputMethods(value)
        if (value) canvas.requestFocusInWindow()
    }
    fun setSystemKeys(value: Boolean) {
        if (systemKeys == value) return
        systemKeys = value
        syncSystemKeys()
    }
    private fun syncSystemKeys() {
        systemHook?.setEnabled(systemKeys && accepting && focused && inputReady())
    }
    private fun applyCursor() {
        runCatching {
            canvas.cursor = if (relative && focused) blankCursor ?: Cursor.getDefaultCursor() else Cursor.getDefaultCursor()
        }
    }
    private fun obtainRobot(): java.awt.Robot? = robot ?: runCatching {
        java.awt.Robot(canvas.graphicsConfiguration.device)
    }.getOrNull()?.also { robot = it }
    private fun move(e: MouseEvent) {
        if (!inputReady()) return
        val last = previous
        previous = e.x to e.y
        if (relative) {
            if (warpTarget == (e.x to e.y)) { warpTarget = null; return }
            if (last != null) enqueue(event("mouse_relative") {
                put("dx", (e.x - last.first).coerceIn(-32768, 32767))
                put("dy", (e.y - last.second).coerceIn(-32768, 32767))
            })
            if (canvas.isFocusOwner && (e.x < 8 || e.y < 8 || e.x >= canvas.width - 8 || e.y >= canvas.height - 8)) {
                val center = canvas.width / 2 to canvas.height / 2
                val origin = canvas.locationOnScreen
                val pointer = obtainRobot() ?: return
                warpTarget = center
                previous = center
                runCatching { pointer.mouseMove(origin.x + center.first, origin.y + center.second) }
            }
            return
        }
        val scale = min(canvas.width.toDouble() / videoWidth, canvas.height.toDouble() / videoHeight)
        val width = videoWidth * scale
        val height = videoHeight * scale
        if (width <= 1 || height <= 1) return
        val x = ((e.x - (canvas.width - width) / 2) / (width - 1)).coerceIn(0.0, 1.0)
        val y = ((e.y - (canvas.height - height) / 2) / (height - 1)).coerceIn(0.0, 1.0)
        enqueue(event("mouse_absolute") { put("x", x)
            put("y", y)
            put("reference_width", videoWidth)
            put("reference_height", videoHeight) })
    }
    private val mouse = object : MouseAdapter() {
        override fun mousePressed(e: MouseEvent) { canvas.requestFocusInWindow()
            move(e)
            button(e, true) }
        override fun mouseReleased(e: MouseEvent) = button(e, false)
        override fun mouseMoved(e: MouseEvent) { if (canvas.isFocusOwner) move(e) }
        override fun mouseDragged(e: MouseEvent) { if (canvas.isFocusOwner) move(e) }
        override fun mouseWheelMoved(e: MouseWheelEvent) {
            if (!canvas.isFocusOwner) return
            val amount = (-e.preciseWheelRotation * 120).roundToInt().coerceIn(-32768, 32767)
            enqueue(event("wheel") { put("horizontal", if (e.isShiftDown) amount else 0)
                put("vertical", if (e.isShiftDown) 0 else amount) })
        }
    }
    private fun button(e: MouseEvent, down: Boolean) {
        if (!inputReady()) return
        val name = when (e.button) { 1 -> "left"
            2 -> "middle"
            3 -> "right"
            4 -> "x1"
            5 -> "x2"
            else -> return }
        if (down) buttons.add(e.button) else buttons.remove(e.button)
        enqueue(event("mouse_button") { put("button", name)
            put("action", if (down) "down" else "up") })
    }
    private val keyboard = object : KeyAdapter() {
        override fun keyPressed(e: KeyEvent) {
            if (!inputReady()) return
            val editKey = e.keyCode in setOf(KeyEvent.VK_BACK_SPACE, KeyEvent.VK_DELETE, KeyEvent.VK_ENTER, KeyEvent.VK_TAB,
                KeyEvent.VK_ESCAPE, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN,
                KeyEvent.VK_HOME, KeyEvent.VK_END, KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN)
            if (!textMode || (!composing && (editKey || (e.isControlDown && !e.isAltGraphDown) || e.isMetaDown))) key(e, true)
        }
        override fun keyReleased(e: KeyEvent) {
            if (!inputReady()) return
            if (!textMode || virtualKey(e) in keys) key(e, false)
        }
        override fun keyTyped(e: KeyEvent) {
            if (!inputReady()) return
            if (systemMetaDown) return
            if (!textMode || composing || e.isControlDown || e.isMetaDown || e.keyChar == KeyEvent.CHAR_UNDEFINED || e.keyChar.isISOControl()) return
            val char = e.keyChar
            if (Character.isHighSurrogate(char)) { highSurrogate = char; return }
            val high = highSurrogate
            highSurrogate = null
            if (Character.isLowSurrogate(char)) {
                if (high != null) text("$high$char")
            } else text(char.toString())
        }
    }
    private fun key(e: KeyEvent, down: Boolean) {
        val vk = virtualKey(e) ?: return
        val modifiers = (if (e.isShiftDown) 1 else 0) or (if (e.isControlDown) 2 else 0) or
        (if (e.isAltDown) 4 else 0) or (if (e.isMetaDown) 8 else 0)
        val extended = e.keyCode in setOf(KeyEvent.VK_INSERT, KeyEvent.VK_DELETE, KeyEvent.VK_HOME, KeyEvent.VK_END,
        KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN,
        KeyEvent.VK_DIVIDE, KeyEvent.VK_NUM_LOCK, KeyEvent.VK_WINDOWS, KeyEvent.VK_CONTEXT_MENU, KeyEvent.VK_PRINTSCREEN) ||
        (e.keyLocation == KeyEvent.KEY_LOCATION_RIGHT && e.keyCode in setOf(KeyEvent.VK_CONTROL, KeyEvent.VK_ALT, KeyEvent.VK_ALT_GRAPH)) ||
        (e.keyCode == KeyEvent.VK_ENTER && e.keyLocation == KeyEvent.KEY_LOCATION_NUMPAD)
        injectKey(vk, down, modifiers, extended)
    }
    /** 低级键盘钩子与 AWT 共用同一发送队列；keys 为并发集合，保持按下/抬起配对。 */
    fun injectKey(virtualKey: Int, down: Boolean, modifiers: Int, extended: Boolean) {
        if (virtualKey == 0x5B || virtualKey == 0x5C) systemMetaDown = down
        if (!inputReady()) return
        if (down && !keys.add(virtualKey)) return
        if (!down) keys.remove(virtualKey)
        enqueue(event("key") { put("virtual_key", virtualKey)
            put("action", if (down) "down" else "up")
            put("modifiers", modifiers)
            put("extended", extended)
            put("non_normalized", false) })
    }
    private fun virtualKey(e: KeyEvent): Int? = when (e.keyCode) {
        KeyEvent.VK_ENTER -> 0x0d
        KeyEvent.VK_SHIFT -> if (e.keyLocation == KeyEvent.KEY_LOCATION_RIGHT) 0xa1 else 0xa0
        KeyEvent.VK_CONTROL -> if (e.keyLocation == KeyEvent.KEY_LOCATION_RIGHT) 0xa3 else 0xa2
        KeyEvent.VK_ALT, KeyEvent.VK_ALT_GRAPH -> if (e.keyLocation == KeyEvent.KEY_LOCATION_RIGHT) 0xa5 else 0xa4
        KeyEvent.VK_META, KeyEvent.VK_WINDOWS -> if (e.keyLocation == KeyEvent.KEY_LOCATION_RIGHT) 0x5c else 0x5b
        KeyEvent.VK_CONTEXT_MENU -> 0x5d
        KeyEvent.VK_COMMA -> 0xbc
        KeyEvent.VK_PERIOD -> 0xbe
        KeyEvent.VK_SLASH -> 0xbf
        KeyEvent.VK_SEMICOLON -> 0xba
        KeyEvent.VK_EQUALS -> 0xbb
        KeyEvent.VK_MINUS -> 0xbd
        KeyEvent.VK_OPEN_BRACKET -> 0xdb
        KeyEvent.VK_CLOSE_BRACKET -> 0xdd
        KeyEvent.VK_BACK_SLASH -> 0xdc
        KeyEvent.VK_BACK_QUOTE -> 0xc0
        KeyEvent.VK_QUOTE -> 0xde
        KeyEvent.VK_DELETE -> 0x2e
        KeyEvent.VK_INSERT -> 0x2d
        KeyEvent.VK_PRINTSCREEN -> 0x2c
        else -> e.keyCode.takeIf { it in 1..255 }
    }
    private val ime = object : InputMethodListener {
        override fun inputMethodTextChanged(e: InputMethodEvent) {
            if (!inputReady()) return
            if (!textMode) return
            val iterator = e.text ?: run { composing = false; return }
            composing = iterator.endIndex - iterator.beginIndex > e.committedCharacterCount
            val committed = buildString {
                var c = iterator.first()
                repeat(e.committedCharacterCount) { if (c != CharacterIterator.DONE) append(c)
                    c = iterator.next() }
            }
            if (committed.isNotEmpty()) text(committed)
            e.consume()
        }
        override fun caretPositionChanged(e: InputMethodEvent) = Unit
    }
    fun text(value: String) {
        require('\u0000' !in value)
        if (!inputReady()) return
        // 按 Unicode code point 分块，避免切断 UTF-8；01 继续按 route MTU 分包。
        val part = StringBuilder()
        var bytes = 0
        value.codePoints().forEach { cp ->
            val char = String(Character.toChars(cp))
            val size = char.toByteArray(Charsets.UTF_8).size
            if (bytes + size > 1024) { enqueue(event("utf8_text") { put("text", part.toString()) })
                part.setLength(0)
                bytes = 0 }
            part.append(char)
            bytes += size
        }
        if (part.isNotEmpty()) enqueue(event("utf8_text") { put("text", part.toString()) })
    }
    private val focus = object : FocusAdapter() {
        override fun focusGained(e: FocusEvent) {
            focused = true
            applyCursor()
            syncSystemKeys()
        }
        override fun focusLost(e: FocusEvent) {
            focused = false
            syncSystemKeys()
            applyCursor()
            releaseAll()
        }
    }
    fun attach() {
        canvas.isFocusable = true
        canvas.focusTraversalKeysEnabled = false
        canvas.enableInputMethods(false)
        canvas.apply {
            addMouseListener(mouse)
            addMouseMotionListener(mouse)
            addMouseWheelListener(mouse)
            addKeyListener(keyboard)
            addInputMethodListener(ime)
            addFocusListener(focus)
        }
        focused = canvas.isFocusOwner
        applyCursor()
        syncSystemKeys()
    }
    private fun releaseAll() {
        keys.clear()
        buttons.clear()
        previous = null
        highSurrogate = null
        warpTarget = null
        systemMetaDown = false
        // 失焦/关闭即使发生在播放状态变化后，也必须释放远端已按下的输入。
        if (accepting) queue.enqueue(event("release_all"))
    }
    fun stopAccepting() {
        accepting = false
        systemHook?.setEnabled(false)
        queue.stopAccepting()
        keys.clear()
        buttons.clear()
        previous = null
        systemMetaDown = false
    }
    suspend fun drainAndRelease() = queue.drainAndRelease()
    fun closeAfterStop() {
        accepting = false
        systemHook?.close()
        focused = false
        relative = false
        applyCursor()
        canvas.apply {
            removeMouseListener(mouse)
            removeMouseMotionListener(mouse)
            removeMouseWheelListener(mouse)
            removeKeyListener(keyboard)
            removeInputMethodListener(ime)
            removeFocusListener(focus)
        }
        queue.close()
    }
}
