// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.content.ClipData
import android.content.ClipDescription
import android.os.IBinder
import android.os.PersistableBundle
import java.lang.reflect.Method
import java.util.UUID

/** 直接调用平台 Binder，避免应用 Context 的 UID 与特权进程不匹配。 */
internal class UnicodeClipboard(private val userId: Int) {
    private data class Call(val method: Method, val arguments: Array<Any?>)
    private data class Api(val manager: Any, val set: Call, val description: Call)
    private var api: Api? = null
    private val markerPrefix = "Oreach-${UUID.randomUUID()}"
    private var sequence = 0L

    fun probe() { resolveApi() }

    fun setText(text: String) {
        val resolved = resolveApi()
        val marker = "$markerPrefix-${++sequence}"
        val clip = ClipData.newPlainText(marker, text)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        resolved.set.method.invoke(resolved.manager, clip, *resolved.set.arguments)
        // setPrimaryClip 可被 AppOps 静默拒绝。只核对本次标记，绝不把旧剪贴板误粘贴出去。
        // Root 调 getPrimaryClip 会触发 addActiveOwner 的包归属检查，读描述不经过该分支。
        val description = resolved.description.method.invoke(resolved.manager, *resolved.description.arguments) as? ClipDescription
        check(description?.label?.toString() == marker) { "系统未确认文本剪贴板写入，请检查锁屏、剪贴板权限或用户配置" }
    }

    private fun resolveApi(): Api {
        api?.let { return it }
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "clipboard") as? IBinder ?: error("系统剪贴板服务不可用")
        val manager = Class.forName("android.content.IClipboard\$Stub").getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder) ?: error("系统剪贴板 Binder 不可用")
        val set = resolveCall(manager, "setPrimaryClip", withClip = true)
        val description = resolveCall(manager, "getPrimaryClipDescription", withClip = false)
        return Api(manager, set, description).also { api = it }
    }

    private fun resolveCall(manager: Any, name: String, withClip: Boolean): Call {
        // AOSP 7–9: package；10–13: package/user；14+: package/attribution/user/device。
        // scrcpy v3.2 还覆盖了 attribution 回移与末尾 userOperate 的厂商签名。
        // https://android.googlesource.com/platform/frameworks/base/+/android-14.0.0_r1/core/java/android/content/IClipboard.aidl
        // https://github.com/Genymobile/scrcpy/blob/v3.2/server/src/main/java/com/genymobile/scrcpy/wrappers/ClipboardManager.java
        val signatures = mutableListOf<Array<Any?>>(
            arrayOf("com.android.shell", null, userId, 0),
            arrayOf("com.android.shell", null, userId),
            arrayOf("com.android.shell", userId),
        )
        if (withClip) signatures.add(arrayOf("com.android.shell", null, userId, 0, true))
        if (userId == 0) signatures.add(arrayOf("com.android.shell"))
        for (arguments in signatures) {
            val types = arguments.map { value -> when (value) {
                is Int -> Int::class.javaPrimitiveType!!
                is Boolean -> Boolean::class.javaPrimitiveType!!
                else -> String::class.java
            } }
            val parameters = if (withClip) listOf(ClipData::class.java) + types else types
            try {
                val method = manager.javaClass.getMethod(name, *parameters.toTypedArray()).apply { isAccessible = true }
                return Call(method, arguments)
            } catch (_: NoSuchMethodException) { /* 只尝试已知的平台签名。 */ }
        }
        error("当前 Android 剪贴板接口不兼容：$name，user=$userId")
    }
}
