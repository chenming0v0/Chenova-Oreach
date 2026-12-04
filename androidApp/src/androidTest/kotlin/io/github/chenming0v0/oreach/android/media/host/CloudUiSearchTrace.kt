// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 每次查找独立封存白名单标量；结构签名只在内存保留，绝不序列化节点文本。 */
internal class CloudUiSearchTrace(timeoutMs: Long, attempt: Int, hostListen: Boolean) {
    private val started = SystemClock.elapsedRealtime()
    private val events = JSONArray()
    private val document = JSONObject().put("schema_version", 1).put("attempt", attempt)
        .put("purpose", if (hostListen) "host_listen" else "ui_lookup")
        .put("started_at_epoch_ms", System.currentTimeMillis()).put("budget_ms", timeoutMs)
        .put("idle_timeout_ms", 0).put("gesture_duration_ms", CloudUiSearch.SWIPE_MS)
        .put("events", events)
    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
        "media-evidence/app/ui-search-${UUID.randomUUID()}.json")

    fun <T> record(stage: String, durationMs: Long, observation: CloudSearchObservation<T>?,
                   forward: Boolean, changed: Boolean?) {
        val event = JSONObject().put("stage", stage).put("elapsed_ms", SystemClock.elapsedRealtime() - started)
            .put("duration_ms", durationMs).put("forward", forward)
            .put("layout_changed", changed ?: JSONObject.NULL)
        observation?.let {
            event.put("target_present", it.targetPresent).put("target_accepted", it.target != null)
            it.viewport?.let { view ->
                event.put("container_bounds", JSONArray(view.bounds))
                    .put("candidate_bounds", JSONArray(view.candidates.map { bounds -> JSONArray(bounds) }))
                    .put("sample_complete", view.complete).put("visible_node_count", view.layout.size)
                    .put("visible_registered_controls", view.registeredControls)
                    .put("controls_panel_visible", view.panelVisible)
                    .put("empty_controls_hint_visible", view.emptyControlsVisible)
            }
        }
        events.put(event)
    }

    fun gesture(coordinates: List<Int>, forward: Boolean) {
        events.put(JSONObject().put("stage", "gesture_started").put("forward", forward)
            .put("elapsed_ms", SystemClock.elapsedRealtime() - started)
            .put("coordinates", JSONArray(coordinates)))
    }

    fun close() {
        try {
            file.parentFile?.mkdirs()
            file.writeText(document.put("elapsed_ms", SystemClock.elapsedRealtime() - started).toString(2))
        } catch (_: Exception) { Log.w("CloudUiSearch", "search_trace_write_failed") }
    }
}

/** 只读当前无障碍树；按deadline中止，采样不完整时不能判断滚动已到边界。 */
internal fun sampleSearchViewport(packageName: String, bounds: Rect, candidates: List<List<Int>>,
                                  deadline: Long): CloudSearchViewport {
    val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
    val stack = ArrayDeque<AccessibilityNodeInfo>()
    if (root != null) stack.add(root)
    val layout = mutableListOf<String>()
    var registered = 0
    var panel = false
    var empty = false
    var complete = root != null
    try {
        while (stack.isNotEmpty()) {
            if (SystemClock.elapsedRealtime() >= deadline) { complete = false; break }
            val node = stack.removeLast()
            try {
                val rect = Rect().also(node::getBoundsInScreen)
                if (node.packageName?.toString() == packageName && node.isVisibleToUser && Rect.intersects(bounds, rect)) {
                    layout.add("${node.className}|$rect|${node.isEnabled}|${node.isClickable}|${node.isScrollable}")
                    // 只比较固定控件文案，身份/倒计时等动态文本不参与签名或输出。
                    when (node.text?.toString()) {
                        "本机注册设备" -> registered++
                        "账号协助 · 监听与审批" -> panel = true
                        "登录并注册当前设备后，可开启两分钟协助窗口，在这里审批伙伴的请求。" -> empty = true
                    }
                }
                for (index in 0 until node.childCount) {
                    if (SystemClock.elapsedRealtime() >= deadline) { complete = false; break }
                    node.getChild(index)?.let(stack::add)
                }
            } finally { node.recycle() }
        }
    } finally { stack.forEach { it.recycle() } }
    return CloudSearchViewport(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom), candidates,
        layout, complete && layout.isNotEmpty(), registered, panel, empty)
}
