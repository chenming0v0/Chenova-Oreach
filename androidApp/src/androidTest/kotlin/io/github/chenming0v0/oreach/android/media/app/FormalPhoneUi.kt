// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.os.SystemClock
import androidx.test.uiautomator.By
import io.github.chenming0v0.oreach.android.media.host.CloudUiScroll
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import io.github.chenming0v0.oreach.domain.MediaRole
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 操作正式 PhoneApp 的公开节点，文本走原生 InputConnection；不调用业务 dispatch。 */
internal class FormalPhoneUi(private val ui: CloudMediaUi) {
    private var steps = JSONArray()
    fun reset() { steps = JSONArray() }
    private fun clickable(node: UiObject2): UiObject2? = CloudUiScroll.clickable(node)
    private fun clicked(node: UiObject2) {
        try {
            requireNotNull(clickable(node)) { "正式 UI 节点不可点击：${node.text}" }.click()
        } catch (failure: Exception) {
            // 与普通路径共用现场保存，避免把上一场景的XML误认作本轮失败。
            ui.saveActionFailure(failure)
            throw failure
        }
    }
    private fun option(label: String, step: String) {
        // Compose 合并语义可能把名称、账号和延迟放在同一个文本节点；仍只点击真实可用行。
        ui.await("正式选项 $label", 15_000) {
            ui.device.findObjects(By.textContains(label)).any { clickable(it) != null }
        }
        clicked(ui.device.findObjects(By.textContains(label)).first { clickable(it) != null })
        record(step)
    }
    fun record(step: String) {
        steps.put(JSONObject().put("step", step).put("monotonic_ms", SystemClock.elapsedRealtime()))
        save("formal-path.json")
    }
    fun tap(label: String, step: String = label) {
        ui.tapText(label, timeoutMs = 15_000)
        record(step)
    }
    private fun skipGuide() {
        // 引导可能等待测量后才出现；窗口稳定后通过其真实按钮退出。
        ui.device.waitForIdle()
        ui.device.wait(Until.findObject(By.text("跳过")), 1500)?.let { clicked(it); record("guide_skipped") }
    }
    fun openAssist() {
        skipGuide()
        ui.await("正式底部协助导航", 15_000) { ui.device.findObjects(By.text("远程协助")).isNotEmpty() }
        clicked(ui.device.findObjects(By.text("远程协助")).maxBy { it.visibleBounds.centerY() })
        record("assist_opened")
        skipGuide()
        check(ui.device.wait(Until.hasObject(By.text("开始远控")), 10_000))
    }
    fun connect(host: Boolean, peer: String, target: String?, ready: (() -> Unit)?) {
        if (host) {
            ui.awaitAutomaticHostReady()
            record("host_ready"); ready?.invoke()
            ui.await("同账号会话自动建立") {
                val authorization = ui.app.media.state.value.authorization
                authorization?.role == MediaRole.Host && authorization.peerPublicKey == peer
            }
            record("session_joined")
        } else {
            val field = requireNotNull(ui.device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000))
            field.text = requireNotNull(target)
            ui.hideKeyboardWithoutLeavingActivity()
            record("target_entered")
            tap("开始远控", "lookup_opened")
            option("Media75 cloud", "source_selected")
            tap("查询线路", "routes_requested")
            ui.await("正式真实可用候选", 30_000) { ui.device.findObject(By.text("连接"))?.isEnabled == true }
            option("Media75 cloud", "route_selected")
            tap("连接", "connect_confirmed")
        }
    }
    fun finishRemoteGuide() {
        ui.await("正式远控输入可用", 20_000) {
            val next = ui.device.findObject(By.text("下一步")) ?: ui.device.findObject(By.text("知道了"))
            if (next != null) { clicked(next); record("remote_guide_step"); SystemClock.sleep(300) }
            val value = snapshot().getJSONArray("surface_options")
            value.length() > 0 && value.getJSONObject(value.length() - 1).getBoolean("native_input")
        }
    }
    fun sendText(text: String) {
        tap("键盘", "keyboard_opened"); tap("输入法", "ime_selected")
        ui.await("正式输入法直连已就绪", 5000) {
            var ready = false
            requireNotNull(ui.scenario).onActivity {
                ready = RenderedMarker.media(it.window.decorView)?.onCheckIsTextEditor() == true
            }
            ready
        }
        requireNotNull(ui.scenario).onActivity {
            val view = requireNotNull(RenderedMarker.media(it.window.decorView))
            val editor = requireNotNull(view.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
            check(editor.commitText(text, 1)) { "正式输入法未接受文本" }
        }
        record("text_sent")
        clicked(requireNotNull(ui.device.wait(Until.findObject(By.desc("收起键盘")), 5000)))
        record("keyboard_closed")
    }
    fun snapshot(): JSONObject {
        var value = JSONObject()
        ui.scenario?.onActivity { value = it.formalObservation.snapshot() }
        return value.put("steps", JSONArray(steps.toString()))
    }
    fun save(name: String) { File(ui.evidence, name).writeText(snapshot().toString(2)) }
}
