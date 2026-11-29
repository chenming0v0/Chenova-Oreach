// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import android.content.Intent
import io.github.chenming0v0.oreach.android.media.CloudMediaRouteActivity
import kotlinx.coroutines.runBlocking
import io.github.chenming0v0.oreach.android.OreachApplication
import org.json.JSONObject
import java.io.File

internal class CloudMediaUi : AutoCloseable {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val app get() = context.applicationContext as OreachApplication
    val device = UiDevice.getInstance(instrumentation)
    val args = InstrumentationRegistry.getArguments()
    val directory = File(context.filesDir, "media-fixture").apply { mkdirs() }
    val evidence = File(context.filesDir, "media-evidence/app").apply { mkdirs() }
    var scenario: ActivityScenario<CloudMediaRouteActivity>? = null
    fun open() {
        scenario?.close()
        prepareProfile()
        scenario = ActivityScenario.launch(Intent(context, CloudMediaRouteActivity::class.java)
            .putExtra("bindAddress", args.getString("bindAddress") ?: error("缺少云端绑定地址"))
            .putExtra("advertiseAddress", args.getString("advertiseIp") ?: error("缺少云端通告地址")))
        await("真实注册", 30_000) { runCatching {
            runBlocking { JSONObject(app.native.request("control_plane", """{"op":"status","profile_id":"media75"}""")) }.getBoolean("registered")
        }.getOrDefault(false) }
        tapText("远程协助")
        allowRuntimePermissions()
    }
    fun tapText(label: String) {
        if (!device.hasObject(By.text(label))) {
            val scroll = UiScrollable(UiSelector().scrollable(true))
            if (scroll.exists()) scroll.scrollTextIntoView(label)
        }
        val element = requireNotNull(device.wait(Until.findObject(By.text(label)), 10_000)) { "找不到共享UI $label" }
        check(element.isEnabled) { "共享UI尚不可用：$label" }
        element.click()
    }
    private fun allowRuntimePermissions() {
        repeat(4) {
            val allow = device.wait(Until.findObject(By.res("com.android.permissioncontroller", "permission_allow_button")), 500)
                ?: device.findObject(By.res("com.android.permissioncontroller", "permission_allow_foreground_only_button"))
            allow?.click()
        }
    }
    private fun find(tag: String): androidx.test.uiautomator.UiObject2 {
        if (!device.hasObject(By.desc(tag))) {
            val scroll = UiScrollable(UiSelector().scrollable(true))
            if (scroll.exists()) scroll.scrollIntoView(UiSelector().description(tag))
        }
        return requireNotNull(device.wait(Until.findObject(By.desc(tag)), 5000)) { "找不到 UI $tag" }
    }
    fun tap(tag: String) { find(tag).click() }
    fun fill(tag: String, text: String) { find(tag).text = text }
    fun connect(host: Boolean, peer: String, target: String? = null, ready: (() -> Unit)? = null) {
        await("真实Android平台入口", 15_000) { app.mediaPort.state.value.clientAvailable && app.mediaPort.state.value.hostAvailable }
        if (host) {
            tapText("开启两分钟协助窗口")
            ready?.invoke()
            await("真实控制面待批准请求") {
                val values = runBlocking { JSONObject(app.native.request("control_plane", """{"op":"sessions","profile_id":"media75"}""")) }.getJSONArray("items")
                (0 until values.length()).any { index ->
                    val value = values.getJSONObject(index)
                    value.optString("state") == "pending" && value.getString("requested_grant") == "media_session" &&
                        value.getJSONObject("initiator").getJSONObject("identity_key").getString("public_key") == peer
                }
            }
            tapText("刷新注册与会话状态")
            tapText("核对并批准")
            tapText("确认身份并批准")
        } else {
            val field = requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000))
            field.text = requireNotNull(target)
            device.pressBack()
            tapText("查询 / 刷新远控线路")
            await("真实媒体线路", 15_000) {
                val button = device.findObject(By.text("请求远程控制"))
                button != null && button.isEnabled
            }
            tapText("请求远程控制")
            tapText("确认并发送远控请求")
        }
        allowRuntimePermissions()
        await("批准后的真实伙伴身份") {
            val auth = app.media.state.value.authorization
            if (auth == null) false else {
                check(auth.peerPublicKey == peer && auth.profileId == "media75") { "已批准伙伴身份不匹配" }
                check((auth.role == io.github.chenming0v0.oreach.domain.MediaRole.Host) == host) { "媒体角色不匹配" }
                true
            }
        }
    }
    fun projection(approve: Boolean) { openProjection(); answerProjection(approve) }
    fun openProjection() {
        if (args.getString("audio") == "true") tap("media-audio")
        if (android.os.Build.VERSION.SDK_INT < 34) tap("media-input")
        tap("media-projection")
        allowRuntimePermissions()
        device.waitForIdle()
        device.dumpWindowHierarchy(File(evidence, "projection-dialog.xml"))
        device.takeScreenshot(File(evidence, "projection-dialog.png"))
    }
    fun answerProjection(approve: Boolean) {
        val labels = if (approve) listOf("Start now", "Start", "立即开始", "开始") else listOf("Cancel", "取消")
        val button = labels.firstNotNullOfOrNull { device.wait(Until.findObject(By.text(it)), 1000) }
            ?: error("真实录屏授权框中找不到${if (approve) "同意" else "拒绝"}按钮；已保存层级和截图")
        button.click()
    }
    fun await(label: String, timeoutMs: Long = 60_000, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            if (condition()) return
            app.media.state.value.failure?.let { error("$label: $it") }
            SystemClock.sleep(100)
        }
        saveState(); error("等待 $label 超时")
    }
    fun saveState() {
        val state = app.media.state.value
        File(evidence, "state.json").writeText(JSONObject().put("phase", state.phase).put("failure", state.failure)
            .put("snapshot", state.snapshot).put("capture_id", state.captureId).toString())
        device.takeScreenshot(File(evidence, "last-screen.png"))
        device.dumpWindowHierarchy(File(evidence, "last-window.xml"))
    }
    override fun close() { saveState(); scenario?.close() }
}
