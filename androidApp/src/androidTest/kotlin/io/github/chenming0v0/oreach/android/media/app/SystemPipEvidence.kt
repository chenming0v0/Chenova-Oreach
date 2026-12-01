// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import android.util.AtomicFile
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal object SystemPipEvidence {
    fun metadata(ui: CloudMediaUi): JSONObject {
        fun arg(name: String) = requireNotNull(ui.args.getString(name)) { "缺少 PiP 云端参数 $name" }
        val mode = arg("pipCase")
        require(mode in setOf("control", "watch"))
        UUID.fromString(arg("attempt"))
        return JSONObject().put("status", "running").put("attempt", arg("attempt")).put("case", mode)
            .put("sdk", android.os.Build.VERSION.SDK_INT)
            .put("binding", JSONObject().put("source_sha", arg("sourceSha")).put("run_id", arg("runId"))
                .put("run_attempt", arg("runAttempt")).put("app_apk_sha256", arg("appApkSha256"))
                .put("test_apk_sha256", arg("testApkSha256")))
    }
    fun sameRun(expected: JSONObject, actual: JSONObject) {
        for (key in listOf("attempt", "case")) check(expected.getString(key) == actual.getString(key))
        val binding = expected.getJSONObject("binding")
        for (key in binding.keys()) check(binding.getString(key) == actual.getJSONObject("binding").getString(key))
    }
    fun read(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()
    fun write(file: File, value: JSONObject) {
        val target = AtomicFile(file)
        val stream = target.startWrite()
        try { stream.write(value.toString(2).toByteArray()); target.finishWrite(stream) }
        catch (failure: Throwable) { target.failWrite(stream); throw failure }
    }
    /** 操作云端 AOSP SystemUI 的真实 PiP 菜单；找不到控件时保留失败现场。 */
    fun systemButton(ui: CloudMediaUi, expand: Boolean) {
        val video = requireNotNull(ui.device.wait(Until.findObject(By.desc("media-surface")), 5_000))
        val bounds = video.visibleBounds
        ui.device.click(bounds.centerX(), bounds.centerY())
        val ids = if (expand) listOf("expand_button", "expand") else listOf("dismiss", "dismiss_button")
        val button = ids.firstNotNullOfOrNull { ui.device.wait(Until.findObject(By.res("com.android.systemui", it)), 2_000) }
        if (button == null) {
            ui.device.dumpWindowHierarchy(File(ui.evidence, "pip-system-menu.xml"))
            ui.device.takeScreenshot(File(ui.evidence, "pip-system-menu.png"))
            error("云端 SystemUI 未显示 PiP ${if (expand) "恢复" else "关闭"}按钮")
        }
        button.click()
    }
}
