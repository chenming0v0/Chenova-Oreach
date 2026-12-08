// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.view.Surface

/** 每个特权服务只持有一条屏幕源；应用进程死亡时回收镜像和音频。 */
internal class CaptureUserService(context: Context) : IPrivilegedCaptureService.Stub(), AutoCloseable {
    private val uid = context.applicationInfo.uid
    private val gate = Any()
    private var owner: IBinder? = null
    private var closed = false
    private var awakened = false
    private val display = PrivilegedDisplay()
    private val audio = PrivilegedAudio(context)
    private val death = IBinder.DeathRecipient { close() }

    override fun attachOwner(value: IBinder): String = call {
        synchronized(gate) {
            check(!closed && (owner == null || owner == value)) { "截屏服务已被占用或关闭" }
            if (owner == null) { value.linkToDeath(death, 0); owner = value }
            check(value.isBinderAlive) { "应用已断开" }
        }
    }

    override fun setSurface(value: Surface?, width: Int, height: Int, dpi: Int, sourceWidth: Int, sourceHeight: Int): String = call {
        synchronized(gate) {
            check(!closed && owner?.isBinderAlive == true) { "截屏授权已结束" }
            if (value != null && !awakened) {
                PrivilegedWake.wake()
                awakened = true
            }
            display.attach(value, width, height, dpi, sourceWidth, sourceHeight)
        }
    }

    override fun startAudio(): Boolean = privileged {
        synchronized(gate) { !closed && owner?.isBinderAlive == true && audio.start() }
    }
    override fun readAudio(frames: Int): ByteArray = privileged {
        if (synchronized(gate) { closed || owner?.isBinderAlive != true }) ByteArray(0) else audio.read(frames)
    }
    override fun stop() { privileged { close() } }

    override fun close() {
        synchronized(gate) {
            if (closed) return
            closed = true
            owner?.unlinkToDeath(death, 0); owner = null
            try { display.close() } finally { audio.close() }
        }
    }
    private fun call(block: () -> Unit): String = try { privileged(block); "" }
        catch (error: Exception) { "特权截屏失败：${error.cause?.message ?: error.message}" }
    private fun <T> privileged(block: () -> T): T {
        check(Binder.getCallingUid() == uid) { "调用 UID 与应用不符" }
        val identity = Binder.clearCallingIdentity()
        return try { block() } finally { Binder.restoreCallingIdentity(identity) }
    }
}
