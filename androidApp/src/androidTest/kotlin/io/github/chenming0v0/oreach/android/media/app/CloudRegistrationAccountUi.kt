// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import androidx.test.uiautomator.By
import java.io.File

/** 超时后只切页读取固定状态与错误码，不点击验证或重试注册。 */
internal fun CloudMediaUi.captureRegistrationAccountUi() {
    try {
        // close()会更新通用截图；先保留超时当时的原始页面。
        for (name in listOf("last-screen.png", "last-window.xml")) {
            File(evidence, name).copyTo(File(evidence, "registration-timeout-$name"), overwrite = true)
        }
        check(device.currentPackageName == context.packageName)
        requireNotNull(device.findObject(By.text("服务器"))).click()
        device.waitForIdle()
        val flags = mutableSetOf<String>()
        val codes = mutableSetOf<String>()
        fun observe() {
            val labels = mapOf(
                "token_pending_visible" to "未登录 · 令牌待验证",
                "backend_unavailable_visible" to "当前引擎尚未提供 HTTPS 账号接口。服务器配置可保存，账号验证将在引擎支持后开放。",
                "busy_visible" to "正在处理，请稍候。",
                "registered_device_visible" to "已注册设备 ID",
                "verification_action_visible" to "验证账号并注册 / 刷新设备",
            )
            labels.forEach { (key, text) ->
                if (device.hasObject(By.text(text))) flags.add(key)
            }
            device.findObjects(By.pkg(context.packageName).textContains("（")).forEach { node ->
                Regex("（([a-z_]+)）").find(node.text.orEmpty())?.groupValues?.get(1)?.let { codes.add(it) }
            }
            device.findObjects(By.pkg(context.packageName).textStartsWith("诊断代码：")).forEach { node ->
                codes.add(node.text.orEmpty().removePrefix("诊断代码："))
            }
            registration.accountUi(flags, codes)
        }
        observe()
        // 读取账号页后续视口，记录可见标签；采集失败仍保留原30秒超时。
        repeat(8) {
            val bounds = device.findObject(By.pkg(context.packageName).scrollable(true))?.visibleBounds ?: return
            val x = bounds.left + bounds.width() / 20
            check(device.swipe(x, bounds.bottom - bounds.height() / 5,
                x, bounds.top + bounds.height() / 5, 30))
            device.waitForIdle(1000)
            observe()
        }
    } catch (failure: Exception) {
        registration.accountUiError(failure)
    }
}
