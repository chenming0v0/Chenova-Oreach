// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 当前会话的有限输入队列；绝对/相对鼠标通过触摸手势执行。 */
class AccessibilityInputBridge(private val authorized: () -> Boolean, private val failure: (String) -> Unit) {
    private data class Event(val media: Long, val epoch: Long, val mapping: Long, val kind: Int, val x: Double, val y: Double, val action: Int, val text: ByteArray)
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val queue = ArrayDeque<Event>()
    private var active = false
    private var closed = false
    private var mappingEnabled = false
    private var media = 0L
    private var epoch = 0L
    private var geometry: CaptureGeometry? = null
    private var pendingActivation = false
    private var width = 0
    private var height = 0
    @Volatile private var mappingRevision = 0L
    private var x = 0f
    private var y = 0f
    private var pressed = false
    private var busy = false
    private var strokeX = 0f
    private var strokeY = 0f
    private val stoppedWaiters = mutableListOf<CountDownLatch>()
    private var stroke: GestureDescription.StrokeDescription? = null
    private var path24: Path? = null
    private var down24 = 0L
    private var invalidPointer = false

    internal fun activate(mediaId: Long, generation: Long, value: CaptureGeometry, mappable: Boolean): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        synchronized(lock) {
            check(geometry == null && !closed)
            media = mediaId; epoch = generation
        }
        return updateGeometry(mediaId, generation, value, mappable)
    }
    internal fun updateGeometry(mediaId: Long, generation: Long, value: CaptureGeometry, mappable: Boolean): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        val service = RemoteAccessibilityService.current
        synchronized(lock) {
            if (closed || mediaId != media || generation != epoch) return false
            if (geometry == value && mappingEnabled == mappable && active) return true
            active = false; queue.clear(); mappingRevision++
            geometry = value
            width = value.displayWidth; height = value.displayHeight; mappingEnabled = mappable
            x = width / 2f; y = height / 2f; invalidPointer = false
            pendingActivation = mappable && service != null
        }
        instances.remove(this)
        // 旧手势回调完成并抬起后，才允许新几何事件进入队列。
        finishStroke(service)
        return mappable && service != null
    }
    internal fun pauseAndJoin() {
        check(Looper.myLooper() != Looper.getMainLooper())
        synchronized(lock) { active = false; pendingActivation = false; queue.clear(); mappingRevision++ }
        instances.remove(this)
        awaitRelease()
    }
    fun capabilities(available: Boolean): JSONObject = JSONObject().apply {
        for (key in listOf("relative_mouse", "absolute_mouse", "mouse_buttons", "scroll", "text", "tap", "drag", "global_back", "global_home")) put(key, available)
        // Sunshine 的 pen/touch 共享 feature flag，本轮以鼠标→单触摸提供受限操作。
        put("touch", false); put("raw_keyboard", false); put("requires_accessibility", true)
    }
    fun enqueue(mediaId: Long, generation: Long, kind: Int, nx: Double, ny: Double, action: Int, text: ByteArray): Boolean {
        synchronized(lock) {
            if (!active || !authorized() || mediaId != media || generation != epoch || RemoteAccessibilityService.current == null) return false
            if (!nx.isFinite() || !ny.isFinite() || text.size > 1024 || kind !in 1..6) return false
            if (queue.size >= 64) {
                queue.removeIf { it.kind == 1 || (it.kind == 6 && it.action == 3) }
            }
            val isMove = kind == 1 || (kind == 6 && action == 3)
            if (isMove) {
                val tail = queue.peekLast()
                if (tail != null && tail.kind == kind && tail.media == mediaId &&
                    tail.epoch == generation && tail.mapping == mappingRevision &&
                    (kind == 1 || tail.action == 3)) {
                    queue.removeLast()
                }
            }
            if (queue.size >= 64) {
                if (isMove) return true
                queue.pollFirst()
            }
            queue.addLast(Event(mediaId, generation, mappingRevision, kind, nx, ny, action, text.copyOf()))
        }
        main.post { pump() }
        return true
    }
    private fun pump() {
        if (busy) return
        while (true) {
            val event = synchronized(lock) { if (!active || queue.isEmpty()) null else queue.removeFirst() } ?: return
            if (!authorized()) { release(); return }
            if (event.media != media || event.epoch != epoch || event.mapping != mappingRevision || !synchronized(lock) { active }) continue
            val service = RemoteAccessibilityService.current ?: run { lost(); return }
            when (event.kind) {
                1 -> if (map(event.x, event.y)) { if (pressed) move(service, false) }
                2 -> when (event.action) {
                    1 -> down(service)
                    0 -> up(service)
                    2 -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    3 -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }
                3 -> scroll(service, event.x, event.y)
                4 -> {
                    val action = when (event.action) {
                        0x1b -> AccessibilityService.GLOBAL_ACTION_BACK
                        0x5b -> AccessibilityService.GLOBAL_ACTION_HOME
                        0x09 -> AccessibilityService.GLOBAL_ACTION_RECENTS
                        else -> -1
                    }
                    if (action != -1) service.performGlobalAction(action)
                }
                5 -> text(service, event.text)
                6 -> {
                    if (event.action == 4 || event.action == 7) up(service)
                    else if (map(event.x, event.y)) when (event.action) { 1 -> down(service); 2 -> up(service); 3 -> if (pressed) move(service, false) }
                }
            }
            if (busy) return
        }
    }
    private fun map(nx: Double, ny: Double): Boolean {
        val current = geometry ?: return false
        val point = DisplayInputGeometry.mapVideoPoint(nx, ny, current)
            ?: DisplayInputGeometry.mapVideoPoint(nx.coerceIn(0.0, 1.0), ny.coerceIn(0.0, 1.0), current)
        if (point == null) {
            invalidPointer = false
            return false
        }
        invalidPointer = false
        x = point.x; y = point.y
        return true
    }
    private fun down(service: RemoteAccessibilityService) {
        if (pressed || invalidPointer) return
        pressed = true
        if (Build.VERSION.SDK_INT >= 26) {
            val next = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 1, true)
            dispatch(service, next)
        } else {
            path24 = Path().apply { moveTo(x, y) }; down24 = android.os.SystemClock.uptimeMillis()
            val saved = epoch
            val mapping = mappingRevision
            main.postDelayed({ if (epoch == saved && mappingRevision == mapping && pressed && path24 != null) up(service) }, 1500)
        }
    }
    private fun move(service: RemoteAccessibilityService, finish: Boolean) {
        if (Build.VERSION.SDK_INT >= 26) {
            val previous = stroke ?: return
            val path = Path().apply { moveTo(strokeX, strokeY); lineTo(x, y) }
            dispatch(service, previous.continueStroke(path, 0, if (finish) 1 else 12, !finish))
        } else path24?.lineTo(x, y)
    }
    private fun up(service: RemoteAccessibilityService) {
        if (!pressed) return
        pressed = false
        if (Build.VERSION.SDK_INT >= 26) move(service, true)
        else {
            val path = path24 ?: return
            path24 = null
            val duration = (android.os.SystemClock.uptimeMillis() - down24).coerceIn(40, 1500)
            dispatch(service, GestureDescription.StrokeDescription(path, 0, duration))
        }
    }
    private fun dispatch(service: RemoteAccessibilityService, next: GestureDescription.StrokeDescription) {
        busy = true; stroke = next; strokeX = x; strokeY = y
        val saved = epoch
        val savedMapping = mappingRevision
        val accepted = service.dispatchGesture(GestureDescription.Builder().addStroke(next).build(), object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                busy = false
                if (Build.VERSION.SDK_INT < 26 || !next.willContinue()) stroke = null
                if (!synchronized(lock) { active } || epoch != saved || mappingRevision != savedMapping) finishStroke(service) else pump()
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                busy = false; pressed = false; stroke = null; path24 = null
                if (synchronized(lock) { active } && epoch == saved && mappingRevision == savedMapping) { failure("系统取消了远程手势"); pump() }
                else completeStop()
            }
        }, main)
        if (!accepted) { busy = false; pressed = false; stroke = null; failure("无障碍服务拒绝了手势"); completeStop() }
    }
    private fun scroll(service: RemoteAccessibilityService, horizontal: Double, vertical: Double) {
        if (pressed || invalidPointer || width <= 0 || height <= 0) return
        val distance = (height * 0.2f).coerceIn(180f, 600f)
        val endX = (x - horizontal * distance).toFloat().coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
        val endY = (y - vertical * distance).toFloat().coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
        val path = Path().apply { moveTo(x, y); lineTo(endX, endY) }
        dispatch(service, GestureDescription.StrokeDescription(path, 0, 160))
    }
    private fun text(service: RemoteAccessibilityService, bytes: ByteArray) {
        val value = try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
        catch (error: Exception) { failure("文本不是有效 UTF-8"); return }
        if (value.isEmpty() || value.contains('\u0000')) { failure("文本输入为空或包含无效字符"); return }
        val node = service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (node == null || !node.isEditable || node.isPassword) { failure("当前焦点不是可编辑的普通文本节点"); return }
        val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) failure("系统拒绝了文本替换")
    }
    private fun finishStroke(service: RemoteAccessibilityService?) {
        if (busy) return
        val previous = stroke
        stroke = null; path24 = null; pressed = false
        if (service != null && Build.VERSION.SDK_INT >= 26 && previous?.willContinue() == true) {
            val path = Path().apply { moveTo(strokeX, strokeY) }
            // 从最后已提交的端点抬起；等待回调后才报告输入回收完成。
            val end = previous.continueStroke(path, 0, 1, false)
            dispatch(service, end)
        } else completeStop()
    }
    private fun completeStop() {
        if (!busy && !synchronized(lock) { active }) {
            stoppedWaiters.forEach { it.countDown() }
            stoppedWaiters.clear()
            synchronized(lock) {
                if (pendingActivation && !closed && authorized() && RemoteAccessibilityService.current != null) {
                    active = true; instances.add(this)
                }
                pendingActivation = false
            }
        }
    }
    fun releaseAndJoin() {
        check(Looper.myLooper() != Looper.getMainLooper())
        release()
        awaitRelease()
    }
    private fun awaitRelease() {
        val finished = CountDownLatch(1)
        check(main.post { stoppedWaiters.add(finished); finishStroke(RemoteAccessibilityService.current) })
        check(finished.await(5, TimeUnit.SECONDS)) { "系统未完成输入收尾，不能报告停止完成" }
    }
    fun release() {
        synchronized(lock) { closed = true; active = false; pendingActivation = false; queue.clear(); mappingRevision++ }
        instances.remove(this)
        main.post { finishStroke(RemoteAccessibilityService.current) }
    }
    private fun lost() { release(); failure("无障碍服务已关闭，远程输入已停止") }
    companion object {
        private val instances = CopyOnWriteArraySet<AccessibilityInputBridge>()
        internal fun serviceLost() { instances.forEach { it.lost() } }
    }
}
