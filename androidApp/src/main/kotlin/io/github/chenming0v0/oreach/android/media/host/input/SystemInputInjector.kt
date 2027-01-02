// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/** 只能由 UserService 的输入线程构造和调用，隐藏 API 不进入应用进程。 */
internal class SystemInputInjector(private val context: Context) {
    private data class Api(val manager: Any, val inject: Method, val display: Method?)
    private var api: Api? = null
    private val touch = AndroidTouchState()
    private val keys = AndroidKeyState()
    private val clipboard = UnicodeClipboard(context.applicationInfo.uid / 100_000)
    private val unicode = UnicodeTextInput(clipboard::setText, ::pasteKey, SystemClock::uptimeMillis)
    private var width = 0
    private var height = 0
    private var mouseX = 0f
    private var mouseY = 0f

    fun probe(): String = result {
        check(context.checkPermission("android.permission.INJECT_EVENTS", Process.myPid(), Process.myUid()) ==
            PackageManager.PERMISSION_GRANTED) { permissionError("缺少 INJECT_EVENTS 权限") }
        resolveApi()
        clipboard.probe()
    }

    fun configure(width: Int, height: Int, enabled: Boolean): String {
        val released = releaseAll()
        if (released.isNotEmpty()) return released
        this.width = width
        this.height = height
        mouseX = (width - 1).coerceAtLeast(0) / 2f
        mouseY = (height - 1).coerceAtLeast(0) / 2f
        return if (enabled) probe() else ""
    }

    fun submit(kind: Int, x: Double, y: Double, action: Int, pointerId: Long,
               keyCode: Int, modifiers: Int, flags: Int, pressure: Double): String = result {
        val now = SystemClock.uptimeMillis()
        when (kind) {
            1 -> {
                requirePosition(x, y)
                mouseX = x.toFloat(); mouseY = y.toFloat()
                touch.move(AndroidTouchState.MOUSE_POINTER, mouseX, mouseY, 1f, now)?.let(::motion)
            }
            2 -> {
                require(action in 0..1) { "鼠标按钮动作必须为按下或抬起" }
                when (keyCode) {
                    1 -> if (action == 1) {
                        if (!touch.contains(AndroidTouchState.MOUSE_POINTER)) {
                            motion(touch.down(AndroidTouchState.MOUSE_POINTER, mouseX, mouseY, 1f, now))
                        }
                    } else touch.up(AndroidTouchState.MOUSE_POINTER, now)?.let(::motion)
                    2, 3 -> keys.mouseButton(keyCode, if (keyCode == 2) KeyEvent.KEYCODE_HOME else KeyEvent.KEYCODE_BACK,
                        action == 1, now)?.let(::key)
                    // 侧键不具备触摸对应操作；接收后忽略，避免普通鼠标侧键终止会话。
                    4, 5 -> Unit
                    else -> throw IllegalArgumentException("未知鼠标按钮：$keyCode")
                }
            }
            3 -> {
                require(x.isFinite() && y.isFinite() && x.toFloat().isFinite() && y.toFloat().isFinite()) {
                    "滚轮增量必须是有限数值"
                }
                if (x != 0.0 || y != 0.0) scroll(x.toFloat(), y.toFloat(), now)
            }
            4 -> {
                require(action in 0..1) { "键盘动作必须为按下或抬起" }
                require(modifiers in 0..15 && flags in 0..3) { "键盘修饰位或标志无效" }
                keys.keyFrames(keyCode, action == 1, modifiers, flags, now).forEach(::key)
            }
            5 -> throw IllegalArgumentException("文本事件必须通过 submitText 携带 UTF-8 数据")
            6 -> touch(action, pointerId, x, y, pressure, now)
            else -> throw IllegalArgumentException("未知输入类型：$kind")
        }
    }

    fun submitText(text: ByteArray): String = result { unicode.submit(text) }

    private fun pasteKey(down: Boolean, downTime: Long) {
        // WAIT_FOR_FINISH 防止下一段文本覆盖剪贴板时，前一个 PASTE 仍未读取它。
        inject(KeyEvent(downTime, SystemClock.uptimeMillis(), if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
            KeyEvent.KEYCODE_PASTE, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), mode = 2)
    }

    private fun touch(action: Int, pointer: Long, x: Double, y: Double, pressure: Double, now: Long) {
        if (action == 7) { touch.cancel(now)?.let(::motion); return }
        require(pointer in 0L..0xffff_ffffL) { "触点 ID 必须是 uint32" }
        when (action) {
            0, 6 -> Unit // 首版触摸后端忽略悬停，不创建按下状态。
            1, 3 -> {
                requirePosition(x, y)
                require(pressure.isFinite() && pressure in 0.0..1.0) { "触摸压力必须在 0 到 1 之间" }
                val frame = if (action == 1) touch.down(pointer, x.toFloat(), y.toFloat(), pressure.toFloat(), now)
                    else touch.move(pointer, x.toFloat(), y.toFloat(), pressure.toFloat(), now)
                frame?.let(::motion)
            }
            2 -> {
                val inside = inside(x, y)
                touch.up(pointer, now, if (inside) x.toFloat() else null, if (inside) y.toFloat() else null)?.let(::motion)
            }
            4 -> if (touch.contains(pointer)) touch.cancel(now)?.let(::motion)
            else -> throw IllegalArgumentException("未知触摸动作：$action")
        }
    }

    /** 每个释放事件都尝试执行，某个按键被拒绝不妨碍其余按键抬起。 */
    fun releaseAll(): String {
        val now = SystemClock.uptimeMillis()
        var failure = result { unicode.release() }
        touch.cancel(now)?.let { frame ->
            val error = result { motion(frame) }
            if (failure.isEmpty()) failure = error
        }
        for (frame in keys.releaseAll(now)) {
            val error = result { key(frame) }
            if (failure.isEmpty()) failure = error
        }
        return failure
    }

    private fun inside(x: Double, y: Double) = x.isFinite() && y.isFinite() &&
        x >= 0 && y >= 0 && x < width && y < height

    private fun requirePosition(x: Double, y: Double) {
        require(inside(x, y)) { "输入坐标不在默认显示的有效范围 ${width}×${height} 内" }
    }

    private fun motion(frame: AndroidTouchState.Frame) {
        val properties = frame.contacts.map { contact -> MotionEvent.PointerProperties().apply {
            id = contact.id; toolType = MotionEvent.TOOL_TYPE_FINGER
        } }.toTypedArray()
        val coordinates = frame.contacts.map { contact -> MotionEvent.PointerCoords().apply {
            x = contact.x; y = contact.y; pressure = contact.pressure; size = 1f
        } }.toTypedArray()
        val event = MotionEvent.obtain(frame.downTime, frame.eventTime, frame.action, properties.size,
            properties, coordinates, keys.metaState, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { inject(event); touch.accepted(frame) } finally { event.recycle() }
    }

    private fun scroll(horizontal: Float, vertical: Float, now: Long) {
        val property = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coordinate = MotionEvent.PointerCoords().apply {
            x = mouseX; y = mouseY
            setAxisValue(MotionEvent.AXIS_HSCROLL, horizontal)
            setAxisValue(MotionEvent.AXIS_VSCROLL, vertical)
        }
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(property), arrayOf(coordinate),
            keys.metaState, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try { inject(event) } finally { event.recycle() }
    }

    private fun key(frame: AndroidKeyState.Frame) {
        inject(KeyEvent(frame.downTime, frame.eventTime, if (frame.down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
            frame.code, frame.repeat, frame.metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
        keys.accepted(frame)
    }

    private fun inject(event: InputEvent, mode: Int = 1) {
        val resolved = resolveApi()
        // API 29 起显式指定真实来源显示；旧版本输入默认落到 display 0。
        resolved.display?.invoke(event, 0)
        // WAIT_FOR_RESULT 等待系统接受事件，不能把 Binder 调用成功当成注入成功。
        check(resolved.inject.invoke(resolved.manager, event, mode) == true) {
            permissionError("injectInputEvent 返回 false，系统或厂商拒绝注入")
        }
    }

    private fun resolveApi(): Api {
        api?.let { return it }
        var last: Exception? = null
        for (name in listOf("android.hardware.input.InputManagerGlobal", "android.hardware.input.InputManager")) {
            try {
                val type = Class.forName(name)
                val instance = type.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
                    ?: throw IllegalStateException("$name.getInstance 返回空值")
                val method = type.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
                check(method.returnType == Boolean::class.javaPrimitiveType) { "输入注入接口未返回布尔值" }
                val display = if (Build.VERSION.SDK_INT >= 29)
                    InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) else null
                return Api(instance, method, display).also { api = it }
            } catch (error: Exception) { last = error }
        }
        throw IllegalStateException("当前 Android 系统输入接口不可用：${last?.message}", last)
    }

    private inline fun result(action: () -> Unit): String = try { action(); "" } catch (error: Exception) {
        val cause = if (error is InvocationTargetException) error.targetException else error
        if (cause is SecurityException) permissionError(cause.message ?: "系统拒绝 INJECT_EVENTS 权限")
        else "系统输入处理失败：${cause.message ?: cause.javaClass.simpleName}"
    }

    private fun permissionError(reason: String) = "$reason；请确认 Shizuku 已授权，部分厂商还需开启开发者选项中的“USB 调试（安全设置）”"
}
