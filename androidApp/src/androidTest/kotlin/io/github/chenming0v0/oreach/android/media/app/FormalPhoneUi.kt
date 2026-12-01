// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 只操作正式 PhoneApp 的公开文案和无障碍节点；不调用业务 dispatch。 */
internal class FormalPhoneUi(private val ui: CloudMediaUi) {
    private var steps = JSONArray()
    fun reset() { steps = JSONArray() }
    private fun clickable(node: UiObject2): UiObject2? {
        var target = node
        while (!target.isClickable && target.parent != null) target = requireNotNull(target.parent)
        return target.takeIf { it.isClickable && it.isEnabled }
    }
    private fun clicked(node: UiObject2) = requireNotNull(clickable(node)) { "正式 UI 节点不可点击：${node.text}" }.click()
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
        val found = io.github.chenming0v0.oreach.android.media.host.CloudUiScroll.find(ui.device, ui.context.packageName, By.text(label))
        check(found != null) { "找不到正式 UI $label" }
        ui.await("正式 UI $label", 15_000) { ui.device.findObject(By.text(label))?.isEnabled == true }
        clicked(requireNotNull(ui.device.findObject(By.text(label))))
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
            val label = requireNotNull(io.github.chenming0v0.oreach.android.media.host.CloudUiScroll.find(ui.device, ui.context.packageName, By.text("允许远控本机")))
            var row = label
            var switches = row.findObjects(By.checkable(true))
            while (switches.isEmpty() && row.parent != null) {
                row = requireNotNull(row.parent); switches = row.findObjects(By.checkable(true))
            }
            check(switches.size == 1) { "正式监听行必须有且仅有一个开关" }
            val toggle = switches.single()
            if (!toggle.isChecked) clicked(toggle)
            ui.await("正式监听实际生效", 15_000) {
                val status = runBlocking { JSONObject(ui.app.native.request("control_plane", """{"op":"status","profile_id":"media75"}""")) }
                status.getLong("listening_until") > System.currentTimeMillis() / 1000
            }
            record("listen_enabled"); ready?.invoke()
            ui.await("正式控制面待批准请求") {
                val sessions = runBlocking { JSONObject(ui.app.native.request("control_plane", """{"op":"sessions","profile_id":"media75"}""")) }.getJSONArray("items")
                (0 until sessions.length()).any { index -> sessions.getJSONObject(index).let {
                    it.optString("state") == "pending" && it.getString("requested_grant") == "media_session" &&
                        it.getJSONObject("initiator").getJSONObject("identity_key").getString("public_key") == peer
                } }
            }
            tap("查看协助请求", "requests_opened")
            tap("核对并批准", "approval_reviewed")
            tap("确认批准", "approval_confirmed")
            ui.await("正式批准授权") { ui.app.media.state.value.authorization != null }
            tap("关闭", "approval_closed")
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
        val field = requireNotNull(ui.device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000))
        field.text = text
        ui.hideKeyboardWithoutLeavingActivity()
        tap("发送", "text_sent"); tap("收起", "keyboard_closed")
    }
    fun snapshot(): JSONObject {
        var value = JSONObject()
        ui.scenario?.onActivity { value = it.formalObservation.snapshot() }
        return value.put("steps", JSONArray(steps.toString()))
    }
    fun save(name: String) { File(ui.evidence, name).writeText(snapshot().toString(2)) }
}
