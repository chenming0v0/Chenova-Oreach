// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import android.opengl.GLES20
import android.opengl.GLES30
import io.github.ivorisnoob.smoothmotion.core.ComputeMotionEngine
import io.github.ivorisnoob.smoothmotion.core.GlFrame

/** 复用亮度金字塔，GPU 完成查询不阻塞解码线程或显示线程。 */
internal class GapGpu : AutoCloseable {
    private val engine = ComputeMotionEngine()
    private var ready = false
    private var shape = Triple(0, 0, 0)
    private var reference = -1L
    private var span = 0L
    private var fence = 0L
    private var started = 0L
    private var query = 0
    private var timed = false
    fun open() {
        engine.buildExtrapolator(); ready = true
        timed = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty().split(' ').contains("GL_EXT_disjoint_timer_query")
        if (timed) {
            val ids = IntArray(1); GLES30.glGenQueries(1, ids, 0); query = ids[0]
        }
    }
    fun estimate(old: GlFrame, current: GlFrame, oldId: Long, id: Long, pairNs: Long, longSide: Int) {
        check(ready)
        check(fence == 0L)
        started = System.nanoTime()
        if (timed) GLES30.glBeginQuery(0x88BF, query)
        val nextShape = Triple(current.width, current.height, longSide)
        if (shape != nextShape) {
            engine.configureSearch(current.width, current.height, longSide)
            shape = nextShape; reference = -1; span = 0
        }
        if (reference != oldId) {
            engine.forgetHistory()
            engine.prepareReference(old)
        } else engine.scaleHistory(if (span > 0) pairNs.toFloat() / span else 1f)
        engine.estimate(current)
        engine.promoteCurrent()
        reference = id; span = pairNs
        if (timed) GLES30.glEndQuery(0x88BF)
        fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        check(fence != 0L)
        GLES20.glFlush()
    }
    /** -1 表示仍在计算；返回值包含驱动提交和 GPU 完成的耗时。 */
    fun completedNs(now: Long): Long {
        if (fence == 0L) return 0
        val status = GLES30.glClientWaitSync(fence, 0, 0)
        if (status == GLES30.GL_TIMEOUT_EXPIRED) return -1
        check(status != GLES30.GL_WAIT_FAILED)
        GLES30.glDeleteSync(fence); fence = 0
        if (timed) {
            val value = IntArray(1)
            GLES20.glGetIntegerv(0x8FBB, value, 0)
            if (value[0] == 0) {
                GLES30.glGetQueryObjectuiv(query, GLES30.GL_QUERY_RESULT_AVAILABLE, value, 0)
                if (value[0] != 0) {
                    GLES30.glGetQueryObjectuiv(query, GLES30.GL_QUERY_RESULT, value, 0)
                    return value[0].toLong() and 0xffffffffL
                }
            }
        }
        return now - started
    }
    fun predict(current: GlFrame, previous: GlFrame, target: GlFrame, lead: Float) {
        check(fence == 0L)
        started = System.nanoTime()
        if (timed) GLES30.glBeginQuery(0x88BF, query)
        engine.extrapolate(current, previous, target, lead)
        if (timed) GLES30.glEndQuery(0x88BF)
        fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        check(fence != 0L)
        GLES20.glFlush()
    }
    fun reset() { reference = -1; span = 0; if (ready) engine.forgetHistory() }
    override fun close() {
        if (fence != 0L) GLES30.glDeleteSync(fence)
        fence = 0
        if (query != 0) GLES30.glDeleteQueries(1, intArrayOf(query), 0)
        query = 0
        // 编译一半失败也要回收已经建立的程序。
        engine.release(); ready = false; reference = -1
    }
}
