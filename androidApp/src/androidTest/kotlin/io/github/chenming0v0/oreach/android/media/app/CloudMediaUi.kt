// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import io.github.chenming0v0.oreach.android.media.host.CloudUiScroll
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import android.content.Intent
import io.github.chenming0v0.oreach.android.media.CloudMediaRouteActivity
import kotlinx.coroutines.runBlocking
import io.github.chenming0v0.oreach.android.OreachApplication
import org.json.JSONObject
import java.io.File

internal class CloudMediaUi(val formal: Boolean = false) : AutoCloseable {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val app get() = context.applicationContext as OreachApplication
    val device = UiDevice.getInstance(instrumentation)
    val args = InstrumentationRegistry.getArguments()
    val directory = File(context.filesDir, "media-fixture").apply { mkdirs() }
    val evidence = File(context.filesDir, "media-evidence/app").apply { mkdirs() }
    var scenario: ActivityScenario<CloudMediaRouteActivity>? = null
    val registration = CloudRegistrationDiagnostics(evidence)
    val formalUi by lazy { FormalPhoneUi(this) }
    fun open() {
        if (registration.attemptNumber == 0) File(evidence, "registration-requests.jsonl").delete()
        val diagnosticAttempt = registration.begin()
        try {
            scenario?.close()
            if (formal) formalUi.reset()
            prepareProfile()
            registration.stage(CloudRegistrationDiagnostics.Stage.activity_launch_requested)
            scenario = ActivityScenario.launch(Intent(context, CloudMediaRouteActivity::class.java)
                .putExtra("diagnosticAttempt", diagnosticAttempt)
                .putExtra("uiRoot", if (formal) "PhoneApp" else "OreachApp")
                .putExtra("bindAddress", args.getString("bindAddress") ?: error("缺少云端绑定地址"))
                .putExtra("advertiseAddress", args.getString("advertiseIp") ?: error("缺少云端通告地址")))
            registration.stage(CloudRegistrationDiagnostics.Stage.activity_resumed)
            registration.stage(CloudRegistrationDiagnostics.Stage.registration_wait_started)
            await("真实注册", 30_000) {
                try {
                    val status = runBlocking { JSONObject(app.native.request("control_plane", """{"op":"status","profile_id":"media75"}""")) }
                    status.getBoolean("registered").also { registration.response(status, it) }
                } catch (failure: Exception) {
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    registration.pollError(failure)
                    false
                }
            }
            registration.registered()
        } catch (failure: Throwable) {
            registration.failed(failure)
            if (failure is IllegalStateException && failure.message == "等待 真实注册 超时") {
                captureRegistrationAccountUi()
            }
            throw failure
        }
        if (formal) formalUi.openAssist() else tapText("远程协助")
        allowRuntimePermissions()
    }
    fun tapText(label: String, timeoutMs: Long = 10_000, scroll: Boolean = true, evidenceName: String? = null) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        try {
            val target = CloudUiScroll.find(device, context.packageName, By.text(label),
                (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0),
                requireClickable = true, allowScroll = scroll, attempt = registration.attemptNumber,
                hostListen = label == "开启两分钟协助窗口")
                ?: error("等待 可点击共享UI $label 超时")
            evidenceName?.let { saveWindow("$it-before") }
            CloudUiScroll.withoutIdleWait {
                // 无截图时消费刚找到的节点；保存层级后重新定位，仍核验全部祖先。
                check(SystemClock.elapsedRealtime() <= deadline) { "共享UI点击前定位预算耗尽：$label" }
                val fresh = if (evidenceName == null) target else device.findObject(By.text(label))
                val clickable = CloudUiScroll.clickable(fresh, deadline)
                check(clickable != null && SystemClock.elapsedRealtime() <= deadline) { "共享UI点击前已不可用或预算耗尽：$label" }
                clickable.click()
            }
            evidenceName?.let { saveWindow("$it-after") }
        } catch (failure: Exception) {
            saveActionFailure(failure)
            throw failure
        }
    }
    internal fun saveActionFailure(failure: Exception) {
        try { saveWindow("ui-action-failure") } catch (_: Exception) {
            failure.addSuppressed(IllegalStateException("保存UI操作现场失败"))
        }
    }
    private fun saveWindow(name: String) {
        device.takeScreenshot(File(evidence, "$name.png"))
        device.dumpWindowHierarchy(File(evidence, "$name.xml"))
    }
    private fun allowRuntimePermissions() {
        repeat(4) {
            val allow = device.wait(Until.findObject(By.res("com.android.permissioncontroller", "permission_allow_button")), 500)
                ?: device.findObject(By.res("com.android.permissioncontroller", "permission_allow_foreground_only_button"))
            allow?.click()
        }
    }
    private fun find(tag: String): androidx.test.uiautomator.UiObject2 {
        return requireNotNull(CloudUiScroll.find(device, context.packageName, By.desc(tag))
            ?: device.wait(Until.findObject(By.desc(tag)), 5000)) {
            saveState()
            "找不到 UI $tag；已保存层级和截图"
        }
    }
    fun tap(tag: String) { find(tag).click() }
    fun fill(tag: String, text: String) { find(tag).text = text }
    fun connect(host: Boolean, peer: String, target: String? = null, ready: (() -> Unit)? = null) {
        await("真实Android平台入口", 15_000) { app.mediaPort.state.value.clientAvailable && app.mediaPort.state.value.hostAvailable }
        if (formal) formalUi.connect(host, peer, target, ready)
        else if (host) {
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
            hideKeyboardWithoutLeavingActivity()
            tapText("查询 / 刷新远控线路")
            tapText("请求远程控制", timeoutMs = 15_000, evidenceName = "request-control")
            tapText("确认并发送远控请求", scroll = false)
        }
        allowRuntimePermissions()
        await("批准后的真实伙伴身份") {
            val auth = app.media.state.value.authorization
            if (auth == null) false else {
                check(auth.peerPublicKey == peer && auth.profileId == "media75") { "已批准伙伴身份不匹配" }
                check(auth.generation > 0uL && auth.sessionId.isNotBlank()) { "批准缺少会话或代次" }
                check((auth.role == io.github.chenming0v0.oreach.domain.MediaRole.Host) == host) { "媒体角色不匹配" }
                true
            }
        }
    }
    fun projection(
        approve: Boolean,
        requestAudio: Boolean = args.getString("audio") == "true",
        allowAudioPermission: Boolean = true,
        requestInput: Boolean = true,
    ) {
        openProjection(requestAudio, allowAudioPermission, requestInput)
        answerProjection(approve)
    }
    fun openProjection(
        requestAudio: Boolean = args.getString("audio") == "true",
        allowAudioPermission: Boolean = true,
        requestInput: Boolean = true,
    ) {
        if (requestAudio) tap("media-audio")
        if (requestInput) tap("media-input")
        tap("media-projection")
        if (requestAudio) answerAudioPermission(allowAudioPermission) else allowRuntimePermissions()
        device.waitForIdle()
        device.dumpWindowHierarchy(File(evidence, "projection-dialog.xml"))
        device.takeScreenshot(File(evidence, "projection-dialog.png"))
    }
    fun revokeRecordAudio() {
        val command = "pm revoke ${context.packageName} android.permission.RECORD_AUDIO && " +
            "pm clear-permission-flags ${context.packageName} android.permission.RECORD_AUDIO user-set user-fixed && " +
            "printf 'permission-revoked\\n'"
        val output = android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText() }
        check(output.contains("permission-revoked")) { "系统没有完成 RECORD_AUDIO 撤权：$output" }
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50)
        }
        check(androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_DENIED) { "系统 RECORD_AUDIO 权限仍处于授予状态" }
        File(evidence, "record-audio-revoke.txt").writeText(output)
    }
    private fun answerAudioPermission(allow: Boolean) {
        val packageName = "com.android.permissioncontroller"
        val resources = if (allow) listOf("permission_allow_button", "permission_allow_foreground_only_button", "permission_allow_one_time_button")
            else listOf("permission_deny_button", "permission_deny_and_dont_ask_again_button")
        val button = resources.firstNotNullOfOrNull { device.wait(Until.findObject(By.res(packageName, it)), 1200) }
            ?: run {
                val labels = if (allow) listOf("Allow", "允许", "While using the app") else listOf("Deny", "Don’t allow", "不允许")
                labels.firstNotNullOfOrNull { device.wait(Until.findObject(By.text(it)), 500) }
            }
        if (button != null) button.click()
        else if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            error("录音权限弹窗未出现，无法记录允许/拒绝结果")
        }
        device.waitForIdle()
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
        val failure = IllegalStateException("等待 $label 超时")
        try { saveState() } catch (_: Exception) {
            failure.addSuppressed(IllegalStateException("保存超时状态失败"))
        }
        throw failure
    }
    fun saveState() {
        val state = app.media.state.value
        File(evidence, "state.json").writeText(JSONObject().put("phase", state.phase).put("failure", state.failure)
            .put("snapshot", state.snapshot).put("capture_id", state.captureId).toString())
        if (formal) formalUi.save("formal-path.json")
        device.takeScreenshot(File(evidence, "last-screen.png"))
        device.dumpWindowHierarchy(File(evidence, "last-window.xml"))
    }
    override fun close() { saveState(); scenario?.close() }
}
