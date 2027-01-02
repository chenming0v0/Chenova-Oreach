// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.content.Context
import android.os.Binder
import android.os.IBinder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Shizuku v13 使用应用 Context 构造本服务；不提供无法确定应用 UID 的无参入口。 */
class InputUserService(private val context: Context) : IHostInputService.Stub() {
    private data class Session(val media: Long, val generation: Long, val revision: Long,
                               val width: Int, val height: Int, val enabled: Boolean, val released: Boolean = false)
    private class Work(val epoch: Long, val stop: Boolean = false, val fatal: Boolean = false,
                       val coalesceable: Boolean = false,
                       val action: (SystemInputInjector) -> String) {
        val done = CountDownLatch(1)
        var result = ""
        fun finish(value: String) { result = value; done.countDown() }
    }

    private val expectedUid = context.applicationInfo.uid
    private val gate = Any()
    private val queue = ArrayBlockingQueue<Work>(64)
    private var owner: IBinder? = null
    private var session: Session? = null
    private var epoch = 0L
    private var closing = false
    private val capture = io.github.chenming0v0.oreach.android.media.host.capture.CaptureUserService(context)
    private val ownerDeath = IBinder.DeathRecipient { shutdown() }
    private val worker = Thread({ pump(SystemInputInjector(context)) }, "oreach-privileged-input").apply { start() }

    override fun attachOwner(owner: IBinder): String = entry(requireOwner = false) {
        synchronized(gate) {
            ownerError(false)?.let { return@synchronized it }
            if (this.owner == owner) return@synchronized ""
            if (this.owner != null) return@synchronized "输入服务已绑定其他 owner，必须重新创建服务"
            if (!owner.isBinderAlive) return@synchronized "应用 owner 已失效"
            try {
                owner.linkToDeath(ownerDeath, 0)
                this.owner = owner
                ""
            } catch (error: Exception) { "无法监听应用 owner：${error.message}" }
        }
    }

    override fun probe(): String = entry { enqueue { it.probe() } }

    override fun captureService(): IBinder {
        check(Binder.getCallingUid() == expectedUid) { "调用 UID 与应用不符" }
        synchronized(gate) { check(ownerError() == null) { "特权服务授权已结束" } }
        return capture
    }

    override fun grantAccessibilityRecovery(): String = entry {
        synchronized(gate) { if (session?.enabled == true) return@entry "请结束共享后再申请自动恢复权限" }
        enqueue { io.github.chenming0v0.oreach.android.privileges.PrivilegedPermissionGrant.grant(context) }
    }

    override fun configure(media: Long, generation: Long, revision: Long, width: Int, height: Int, enabled: Boolean): String = entry {
        val work: Work
        synchronized(gate) {
            ownerError()?.let { return@entry it }
            if (media <= 0 || generation < 0 || revision < 0 || width < 0 || height < 0 || (enabled && (width == 0 || height == 0))) {
                return@entry "会话、世代、几何版本或屏幕尺寸无效"
            }
            val previous = session
            if (previous != null) {
                if (previous.media != media && !previous.released) return@entry "请先释放当前媒体会话，再配置新媒体"
                if (previous.media == media) {
                    if (generation < previous.generation) return@entry "输入 generation 已过期"
                    if (generation == previous.generation) {
                        if (previous.released) return@entry "当前输入世代已释放，请使用新 generation"
                        if (revision < previous.revision) return@entry "输入几何 revision 已过期"
                        if (revision == previous.revision && (width != previous.width || height != previous.height)) {
                            return@entry "屏幕尺寸已变化，必须更新输入几何 revision"
                        }
                    }
                }
            }
            session = Session(media, generation, revision, width, height, enabled)
            barrier("输入会话或几何已切换")
            work = Work(epoch, fatal = true) { it.configure(width, height, enabled) }
            queue.add(work)
        }
        await(work)
    }

    override fun submit(media: Long, generation: Long, revision: Long, kind: Int, x: Double, y: Double,
                        action: Int, pointerId: Long, keyCode: Int, modifiers: Int, flags: Int, pressure: Double): String = entry {
        val isMove = kind == 1 || (kind == 6 && action == 3)
        enqueueInput(media, generation, revision, coalesceable = isMove) { it.submit(kind, x, y, action, pointerId, keyCode, modifiers, flags, pressure) }
    }

    override fun submitText(media: Long, generation: Long, revision: Long, text: ByteArray?): String = entry {
        if (text == null || text.size !in 1..UnicodeTextInput.MAX_BYTES) return@entry "文本必须是 1 到 1024 字节的 UTF-8"
        val payload = text.copyOf()
        enqueueInput(media, generation, revision) { it.submitText(payload) }
    }

    private fun enqueueInput(media: Long, generation: Long, revision: Long, coalesceable: Boolean = false,
                             action: (SystemInputInjector) -> String): String =
        enqueue(fatal = false, coalesceable = coalesceable, validate = {
            val current = session
            when {
                current == null || current.media != media || current.generation != generation -> "输入媒体或 generation 已失效"
                current.revision != revision -> "输入几何 revision 已失效"
                !current.enabled || current.released -> "当前会话已暂停输入或已释放"
                else -> null
            }
        }, action = action)

    override fun release(media: Long, generation: Long): String = entry {
        val work: Work
        synchronized(gate) {
            ownerError()?.let { return@entry it }
            val current = session
            if (current == null || current.media != media || current.generation != generation) return@entry "释放请求的媒体或 generation 已失效"
            session = current.copy(enabled = false, released = true)
            barrier("当前输入世代已释放")
            work = Work(epoch) { it.releaseAll() }
            queue.add(work)
        }
        await(work)
    }

    override fun destroy() {
        // Shizuku 以服务所在的 shell/root UID 调用保留的销毁事务。
        val caller = Binder.getCallingUid()
        if (caller != expectedUid && caller != android.os.Process.myUid()) throw SecurityException("调用 UID 无权关闭输入服务")
        // 清理和进程退出都由唯一输入线程完成，销毁通知不再接受新的输入。
        shutdown()
    }

    private fun entry(requireOwner: Boolean = true, action: () -> String): String {
        if (Binder.getCallingUid() != expectedUid) return "调用 UID 与 Oreach 应用不符"
        synchronized(gate) { ownerError(requireOwner)?.let { return it } }
        val identity = Binder.clearCallingIdentity()
        return try { action() } finally { Binder.restoreCallingIdentity(identity) }
    }

    /** 必须持有 gate；工作执行前还会校验一次 owner 与 epoch。 */
    private fun ownerError(required: Boolean = true): String? = when {
        closing -> "输入服务正在关闭"
        required && owner == null -> "请先绑定应用 owner"
        owner != null && owner?.isBinderAlive != true -> "应用 owner 已失效"
        else -> null
    }

    private fun enqueue(fatal: Boolean = false, coalesceable: Boolean = false,
                        validate: () -> String? = { null },
                        action: (SystemInputInjector) -> String): String {
        val work: Work
        synchronized(gate) {
            ownerError()?.let { return it }
            validate()?.let { return it }
            work = Work(epoch, fatal = fatal, coalesceable = coalesceable, action = action)
            if (!queue.offer(work)) {
                val iter = queue.iterator()
                while (iter.hasNext()) {
                    val item = iter.next()
                    if (item.coalesceable) {
                        iter.remove()
                        item.finish("")
                    }
                }
                if (!queue.offer(work)) {
                    return if (coalesceable) "" else "输入队列已满，已丢弃当前事件"
                }
            }
        }
        return await(work)
    }

    /** 作废等待中的操作；已开始的注入先结束，随后执行同一线程上的清理屏障。 */
    private fun barrier(reason: String) {
        epoch++
        while (true) (queue.poll() ?: break).finish(reason)
    }

    private fun await(work: Work): String = try {
        if (work.done.await(10, TimeUnit.SECONDS)) work.result else {
            shutdown()
            "系统输入处理超时，服务已停止接收输入并安排释放"
        }
    } catch (_: InterruptedException) {
        shutdown()
        Thread.currentThread().interrupt()
        "等待输入执行被中断，服务已停止接收输入"
    }

    private fun shutdown() {
        synchronized(gate) {
            if (closing) return
            closing = true
            session = session?.copy(enabled = false, released = true)
            barrier("输入服务已关闭")
            queue.add(Work(epoch, stop = true) { it.releaseAll() })
        }
    }

    private fun pump(injector: SystemInputInjector) {
        while (true) {
            val work = queue.take()
            val rejected = synchronized(gate) {
                if (work.epoch != epoch) "输入会话或几何已失效" else if (work.stop) null else ownerError()
            }
            if (rejected != null) { work.finish(rejected); continue }
            val identity = Binder.clearCallingIdentity()
            try {
                val result = try { work.action(injector) } catch (error: Exception) { "输入执行失败：${error.message}" }
                if (result.isNotEmpty() && work.fatal) {
                    synchronized(gate) {
                        if (work.epoch == epoch) {
                            session = session?.copy(enabled = false)
                            barrier("输入注入失败，队列已停止")
                        }
                    }
                    injector.releaseAll()
                }
                work.finish(result)
            } finally { Binder.restoreCallingIdentity(identity) }
            if (work.stop) {
                try {
                    capture.close()
                    synchronized(gate) { owner?.unlinkToDeath(ownerDeath, 0); owner = null }
                } finally { exitProcess(0) }
            }
        }
    }
}
