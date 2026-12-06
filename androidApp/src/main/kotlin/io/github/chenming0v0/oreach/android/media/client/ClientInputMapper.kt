// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.RectF
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.RequiresApi
import io.github.chenming0v0.oreach.domain.StreamPointerBounds
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** sendBatch 必须同步接受整批入队；队满/失败抛出异常，由应用显示输入错误。 */
class ClientInputMapper(private val sendBatch: (String) -> Unit) {
    enum class TouchMode { DIRECT, TRACKPAD }
    data class Capabilities(
        val absoluteMouse: Boolean, val relativeMouse: Boolean, val mouseButtons: Boolean,
        val scroll: Boolean, val rawKeyboard: Boolean, val text: Boolean, val touch: Boolean,
        val globalBack: Boolean = false, val globalHome: Boolean = false,
    )
    private companion object {
        // 与上游 moonlight-android RelativeTouchContext 的双指滚动阈值/倍率一致。
        const val SCROLL_THRESHOLD_PX = 25f
        const val SCROLL_SPEED_FACTOR = 5f
    }
    var capabilities = Capabilities(false, false, false, false, false, false, false)
    internal val cursor = VirtualCursor()
    private var virtualInput = false
    var supportsLocalCursor = false
        set(value) {
            if (field == value) return
            if (!value && virtualInput) releaseAll()
            field = value
            showTrackpadCursor()
        }
    var nativePointerEnabled = true
        set(value) {
            if (field == value) return
            if (!value) releaseAll()
            field = value
            showTrackpadCursor()
        }
    private var pointerCaptured = false
    var touchMode = TouchMode.DIRECT
        set(value) { if (field != value) { releaseAll(); field = value; showTrackpadCursor() } }
    var textMode = false
        set(value) { if (field != value) { releaseAll(); field = value; showTrackpadCursor() } }
    var rightButtonMode = false
        set(value) { if (field != value) { releaseAll(); field = value; showTrackpadCursor() } }
    private val touchButton get() = if (rightButtonMode) "right" else "left"
    private var mediaId = 0L
    private var generation = 0L
    private var connected = false
    private var focused = false
    private var remoteWidth = 1
    private var remoteHeight = 1
    private var content = RectF()
    private val pointers = mutableSetOf<Int>()
    private var primary = -1
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var dragging = false
    private var mouseButtons = 0
    private var held = false
    private val heldKeys = mutableSetOf<Pair<Int, Int>>()
    private var scrollIds: Pair<Int, Int>? = null
    private var scrollLastX = 0f
    private var scrollLastY = 0f
    private var scrollDistance = 0f
    private var gestureIgnored = false
    private val ready get() = connected && focused && mediaId != 0L

    fun session(id: Long, epoch: Long, active: Boolean) {
        if (id == mediaId && epoch == generation && active == connected) return
        releaseAll()
        if (id != mediaId || epoch != generation) cursor.reset()
        mediaId = id; generation = epoch; connected = active
        showTrackpadCursor()
    }
    fun focus(value: Boolean) {
        if (focused == value) return
        if (!value) releaseAll()
        focused = value
        showTrackpadCursor()
    }
    fun pointerCaptureChanged(value: Boolean) {
        if (pointerCaptured != value) {
            if (!value || virtualInput) releaseAll()
            pointerCaptured = value
            showTrackpadCursor()
        }
    }
    fun geometry(rect: RectF, width: Int, height: Int, frameWidth: Int = width, frameHeight: Int = height) {
        require(width in 1..32767 && height in 1..32767)
        releaseAll()
        cursor.bounds = StreamPointerBounds(width, height, frameWidth, frameHeight)
        content = RectF(rect); remoteWidth = width; remoteHeight = height
        showTrackpadCursor()
    }
    /** pinch 期间只更新逆映射矩形；手势切换处已先释放远端按键。 */
    fun transformedGeometry(rect: RectF) { content = RectF(rect) }
    private fun event(kind: String) = JSONObject().put("kind", kind)
    private fun emit(events: List<JSONObject>) {
        if (!ready || events.isEmpty()) return
        events.chunked(32).forEach { batch ->
            sendBatch(JSONObject().put("schema_version", 1).put("media_id", mediaId).put("generation", generation)
                .put("events", JSONArray(batch)).toString())
        }
    }
    fun releaseAll() {
        cursor.hide()
        if (connected && mediaId != 0L && (held || virtualInput)) {
            sendBatch(JSONObject().put("schema_version", 1).put("media_id", mediaId).put("generation", generation)
                .put("events", JSONArray().put(event("release_all"))).toString())
        }
        virtualInput = false
        heldKeys.clear()
        pointers.clear(); primary = -1; dragging = false; mouseButtons = 0; held = false
        scrollIds = null; scrollLastX = 0f; scrollLastY = 0f; scrollDistance = 0f; gestureIgnored = false
    }
    private fun position(x: Float, y: Float) = Pair(
        ((x - content.left) / content.width().coerceAtLeast(1f)).coerceIn(0f, 1f),
        ((y - content.top) / content.height().coerceAtLeast(1f)).coerceIn(0f, 1f),
    )
    private fun absolute(x: Float, y: Float): JSONObject {
        val (nx, ny) = position(x, y)
        return event("mouse_absolute").put("x", nx).put("y", ny)
            .put("reference_width", remoteWidth).put("reference_height", remoteHeight)
    }
    private val canDrawCursor get() = supportsLocalCursor && capabilities.absoluteMouse && nativePointerEnabled &&
        ready && !pointerCaptured && content.width() > 1f && content.height() > 1f

    internal fun hidesSystemPointer(x: Float, y: Float): Boolean = ready && nativePointerEnabled &&
        capabilities.absoluteMouse && content.contains(x, y) && cursor.bounds.contains(
            (x - content.left) / (content.width() - 1f).coerceAtLeast(1f),
            (y - content.top) / (content.height() - 1f).coerceAtLeast(1f),
        )

    private fun cursorEvent(): JSONObject {
        virtualInput = true
        return event("mouse_virtual").put("x", cursor.x).put("y", cursor.y)
            .put("reference_width", remoteWidth).put("reference_height", remoteHeight)
    }

    internal fun showTrackpadCursor() {
        if (canDrawCursor && touchMode == TouchMode.TRACKPAD && !cursor.visible) {
            cursor.show()
            emit(listOf(cursorEvent()))
        }
    }

    private fun trackpadMove(x: Float, y: Float): JSONObject {
        val dx = x - lastX
        val dy = y - lastY
        if (canDrawCursor) {
            cursor.move(dx, dy, content.width(), content.height())
            return cursorEvent()
        }
        return event("mouse_relative").put("dx", (dx * remoteWidth / content.width()).roundToInt().coerceIn(-32768, 32767))
            .put("dy", (dy * remoteHeight / content.height()).roundToInt().coerceIn(-32768, 32767))
    }

    private fun button(name: String, down: Boolean) = event("mouse_button").put("button", name).put("action", if (down) "down" else "up")
    private fun touch(e: MotionEvent, index: Int, action: String): JSONObject {
        val (x, y) = position(e.getX(index), e.getY(index))
        return event("touch").put("action", action).put("pointer_id", e.getPointerId(index))
            .put("x", x).put("y", y).put("pressure", e.getPressure(index).coerceIn(0f, 1f))
            .put("contact_major", (e.getTouchMajor(index) / content.width().coerceAtLeast(1f)).coerceIn(0f, 1f))
            .put("contact_minor", (e.getTouchMinor(index) / content.height().coerceAtLeast(1f)).coerceIn(0f, 1f))
            .put("rotation_degrees", JSONObject.NULL)
    }
    fun motion(e: MotionEvent): Boolean {
        if (!ready || content.isEmpty) return false
        if (e.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
            if (pointerCaptured || !nativePointerEnabled) return false
            return mouse(e)
        }
        if (!nativePointerEnabled) return false
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) { releaseAll(); return true }
        val index = e.actionIndex
        val id = e.getPointerId(index)
        if (touchMode == TouchMode.DIRECT && e.actionMasked == MotionEvent.ACTION_DOWN && virtualInput) releaseAll()
        if (touchMode == TouchMode.DIRECT && capabilities.touch && !rightButtonMode) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (!content.contains(e.getX(index), e.getY(index))) return false
                    held = true; pointers.add(id); emit(listOf(touch(e, index, "down")))
                }
                MotionEvent.ACTION_MOVE -> emit((0 until e.pointerCount).filter { e.getPointerId(it) in pointers }.map { touch(e, it, "move") })
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (pointers.remove(id)) emit(listOf(touch(e, index, "up")))
                else -> return false
            }
            return true
        }
        if (touchMode == TouchMode.DIRECT && !(capabilities.absoluteMouse && capabilities.mouseButtons)) return false
        if (touchMode == TouchMode.TRACKPAD && !((canDrawCursor || capabilities.relativeMouse) && capabilities.mouseButtons)) return false
        if (gestureIgnored) {
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                gestureIgnored = false; primary = -1; dragging = false
            }
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!content.contains(e.x, e.y)) return false
                showTrackpadCursor()
                primary = id; lastX = e.x; lastY = e.y; downX = e.x; downY = e.y; downTime = e.eventTime
                if (touchMode == TouchMode.DIRECT) { held = true; dragging = true; emit(listOf(absolute(e.x, e.y), button(touchButton, true))) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (scrollIds != null) return true
                if (primary < 0 || e.pointerCount != 2) return false
                if (dragging) emit(listOf(button(touchButton, false)))
                dragging = false
                primary = -1
                if (!capabilities.scroll) {
                    gestureIgnored = true
                    return true
                }
                scrollIds = e.getPointerId(0) to e.getPointerId(1)
                scrollLastX = (e.getX(0) + e.getX(1)) / 2f
                scrollLastY = (e.getY(0) + e.getY(1)) / 2f
                scrollDistance = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                val ids = scrollIds
                if (ids != null) {
                    val first = e.findPointerIndex(ids.first); val second = e.findPointerIndex(ids.second)
                    if (first < 0 || second < 0) { scrollIds = null; gestureIgnored = true; return true }
                    val x = (e.getX(first) + e.getX(second)) / 2f
                    val y = (e.getY(first) + e.getY(second)) / 2f
                    scrollDistance += kotlin.math.abs(x - scrollLastX) + kotlin.math.abs(y - scrollLastY)
                    val dy = y - scrollLastY
                    scrollLastX = x; scrollLastY = y
                    if (scrollDistance >= SCROLL_THRESHOLD_PX) {
                        val vertical = (dy * SCROLL_SPEED_FACTOR).roundToInt().coerceIn(-32768, 32767)
                        if (vertical != 0) emit(listOf(event("wheel").put("horizontal", 0).put("vertical", vertical)))
                    }
                    return true
                }
                val p = e.findPointerIndex(primary); if (p < 0) return false
                val x = e.getX(p); val y = e.getY(p)
                if (touchMode == TouchMode.DIRECT) emit(listOf(absolute(x, y)))
                else {
                    val batch = mutableListOf<JSONObject>()
                    if (!dragging && e.eventTime - downTime >= 350 && kotlin.math.abs(lastX - downX) + kotlin.math.abs(lastY - downY) < 12) {
                        if (canDrawCursor) batch.add(cursorEvent())
                        dragging = true; held = true; batch.add(button(touchButton, true))
                    }
                    batch.add(trackpadMove(x, y))
                    emit(batch)
                }
                lastX = x; lastY = y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val ids = scrollIds
                if (ids != null) {
                    if (id != ids.first && id != ids.second) return true
                    // 滚动结束后的剩余触点不再移动或点击，直到全部抬起。
                    scrollIds = null; gestureIgnored = true; primary = -1; dragging = false
                    return true
                }
                if (id == primary) finishPrimary(e.getX(index), e.getY(index), e.eventTime)
            }
            MotionEvent.ACTION_UP -> {
                if (scrollIds != null) { scrollIds = null; primary = -1; dragging = false; return true }
                if (id == primary) finishPrimary(e.getX(index), e.getY(index), e.eventTime)
            }
            else -> return false
        }
        return true
    }
    private fun finishPrimary(x: Float, y: Float, time: Long) {
        val batch = mutableListOf<JSONObject>()
        val tap = !dragging && time - downTime < 350 && kotlin.math.abs(x - downX) + kotlin.math.abs(y - downY) < 12
        if (touchMode == TouchMode.TRACKPAD && canDrawCursor) {
            batch.add(trackpadMove(x, y))
        } else if (dragging && touchMode == TouchMode.DIRECT) batch.add(absolute(x, y))
        if (tap) { held = true; batch.add(button(touchButton, true)) }
        if (dragging || tap) batch.add(button(touchButton, false))
        emit(batch)
        primary = -1
        dragging = false
    }

    /** Pointer Capture 下系统鼠标坐标使用相对轴；不再按屏幕绝对位置映射。 */
    @RequiresApi(Build.VERSION_CODES.O)
    fun capturedPointer(e: MotionEvent): Boolean {
        if (!ready || !pointerCaptured || !capabilities.relativeMouse) return false
        val mouse = e.source == InputDevice.SOURCE_MOUSE_RELATIVE && e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        val touchpad = e.source == InputDevice.SOURCE_TOUCHPAD
        if (!mouse && !touchpad) return false
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) { pointerCaptureChanged(false); return true }
        val batch = mutableListOf<JSONObject>()
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            // 系统捕获鼠标的 X/Y 已是位移；触摸板使用专门相对轴，历史批次同样不能丢。
            fun delta(axis: Int): Int {
                var value = e.getAxisValue(axis)
                for (sample in 0 until e.historySize) value += e.getHistoricalAxisValue(axis, sample)
                return value.roundToInt().coerceIn(-32768, 32767)
            }
            val dx = delta(if (mouse) MotionEvent.AXIS_X else MotionEvent.AXIS_RELATIVE_X)
            val dy = delta(if (mouse) MotionEvent.AXIS_Y else MotionEvent.AXIS_RELATIVE_Y)
            if (dx != 0 || dy != 0) batch.add(event("mouse_relative").put("dx", dx).put("dy", dy))
        }
        if (capabilities.mouseButtons) {
            val names = listOf(MotionEvent.BUTTON_PRIMARY to "left", MotionEvent.BUTTON_TERTIARY to "middle",
                MotionEvent.BUTTON_SECONDARY to "right", MotionEvent.BUTTON_BACK to "x1", MotionEvent.BUTTON_FORWARD to "x2")
            val buttons = e.buttonState
            names.forEach { (mask, name) -> if ((buttons xor mouseButtons) and mask != 0) batch.add(button(name, buttons and mask != 0)) }
            mouseButtons = buttons
            if (mouseButtons != 0) held = true
        }
        if (e.actionMasked == MotionEvent.ACTION_SCROLL && capabilities.scroll) batch.add(event("wheel")
            .put("horizontal", (e.getAxisValue(MotionEvent.AXIS_HSCROLL) * 120).roundToInt().coerceIn(-32768, 32767))
            .put("vertical", (e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120).roundToInt().coerceIn(-32768, 32767)))
        emit(batch)
        return true
    }
    private fun mouse(e: MotionEvent): Boolean {
        val batch = mutableListOf<JSONObject>()
        val nx = (e.x - content.left) / (content.width() - 1f).coerceAtLeast(1f)
        val ny = (e.y - content.top) / (content.height() - 1f).coerceAtLeast(1f)
        val inside = content.contains(e.x, e.y) && (!canDrawCursor || cursor.bounds.contains(nx, ny))
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) { releaseAll(); return true }
        if ((e.actionMasked == MotionEvent.ACTION_HOVER_EXIT || !inside) && mouseButtons == 0) {
            cursor.hide()
            return false
        }
        if (canDrawCursor) {
            cursor.show(nx, ny)
            batch.add(cursorEvent())
        } else if (capabilities.absoluteMouse) batch.add(absolute(e.x, e.y))
        if (capabilities.mouseButtons) {
            val names = listOf(MotionEvent.BUTTON_PRIMARY to "left", MotionEvent.BUTTON_TERTIARY to "middle",
                MotionEvent.BUTTON_SECONDARY to "right", MotionEvent.BUTTON_BACK to "x1", MotionEvent.BUTTON_FORWARD to "x2")
            val buttons = if (inside) e.buttonState else e.buttonState and mouseButtons
            names.forEach { (mask, name) -> if ((buttons xor mouseButtons) and mask != 0) batch.add(button(name, buttons and mask != 0)) }
            mouseButtons = buttons; if (mouseButtons != 0) held = true
        }
        if (e.actionMasked == MotionEvent.ACTION_SCROLL && capabilities.scroll) batch.add(event("wheel")
            .put("horizontal", (e.getAxisValue(MotionEvent.AXIS_HSCROLL) * 120).roundToInt().coerceIn(-32768, 32767))
            .put("vertical", (e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120).roundToInt().coerceIn(-32768, 32767)))
        emit(batch); return batch.isNotEmpty()
    }
    fun deviceRemoved(deviceId: Int) {
        // 蓝牙断开时系统可能不会再派发抬键。
        if (heldKeys.any { it.first == deviceId }) releaseAll()
    }

    fun textKey(event: KeyEvent): Boolean {
        if (!ready || !textMode || !capabilities.text || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
        if (event.action == KeyEvent.ACTION_MULTIPLE && event.keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            return event.characters?.let(::text) == true
        }
        if (event.action == KeyEvent.ACTION_UP && (event.deviceId to event.keyCode) in heldKeys) return false
        if (!event.isPrintingKey && event.keyCode != KeyEvent.KEYCODE_SPACE) return false
        val point = event.unicodeChar
        if (point !in 1..Character.MAX_CODE_POINT) return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> text(String(Character.toChars(point)))
            KeyEvent.ACTION_UP -> true
            else -> false
        }
    }

    fun key(e: KeyEvent): Boolean {
        if (!ready || !capabilities.rawKeyboard) return false
        if (e.action !in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) return false
        val source = e.deviceId to e.keyCode
        if (textMode && source !in heldKeys && !e.isCtrlPressed && !e.isAltPressed && !e.isMetaPressed &&
            (e.isPrintingKey || e.keyCode == KeyEvent.KEYCODE_SPACE)) return false
        if (e.keyCode == KeyEvent.KEYCODE_BACK && !capabilities.globalBack) return false
        if (e.keyCode == KeyEvent.KEYCODE_HOME && !capabilities.globalHome) return false
        val vk = ClientKeyMap.virtualKey(e.keyCode) ?: return false
        val mods = (if (e.isShiftPressed) 1 else 0) or (if (e.isCtrlPressed) 2 else 0) or
            (if (e.isAltPressed) 4 else 0) or (if (e.isMetaPressed) 8 else 0)
        if (e.action == KeyEvent.ACTION_DOWN) {
            heldKeys.add(source)
            held = true
        } else heldKeys.remove(source)
        emit(listOf(event("key").put("virtual_key", vk).put("action", if (e.action == KeyEvent.ACTION_DOWN) "down" else "up")
            .put("modifiers", mods).put("extended", ClientKeyMap.extended(e.keyCode)).put("non_normalized", true)))
        return true
    }
    fun text(value: CharSequence): Boolean {
        if (!ready || !capabilities.text || value.isEmpty()) return false
        require('\u0000' !in value)
        val batch = mutableListOf<JSONObject>(); val current = StringBuilder(); var size = 0
        var offset = 0
        while (offset < value.length) {
            val point = Character.codePointAt(value, offset)
            offset += Character.charCount(point)
            val next = String(Character.toChars(point)); val bytes = next.toByteArray(Charsets.UTF_8).size
            if (size + bytes > 512) { batch.add(event("utf8_text").put("text", current.toString())); current.clear(); size = 0 }
            current.append(next); size += bytes
        }
        if (current.isNotEmpty()) batch.add(event("utf8_text").put("text", current.toString()))
        emit(batch); return true
    }
    fun imeKey(keyCode: Int): Boolean {
        if (!ready) return false
        val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode); val up = KeyEvent(KeyEvent.ACTION_UP, keyCode)
        return key(down).also { if (it) key(up) }
    }
}
