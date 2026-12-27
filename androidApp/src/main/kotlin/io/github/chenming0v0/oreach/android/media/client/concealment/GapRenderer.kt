// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Surface
import io.github.chenming0v0.oreach.media.client.VideoFrameFeed
import kotlin.math.roundToInt

/** 单线程消费真实解码纹理；真帧先显示，运动搜索只在缺帧时执行。 */
internal class GapRenderer(context: Context, private val surface: Surface, private val ready: (GapRenderer) -> Unit) : AutoCloseable {
    private data class Sample(val id: Long, val pts: Long, val shown: Long)
    private val thread = HandlerThread("Oreach-Framegen").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val power = context.applicationContext.getSystemService(PowerManager::class.java)
    private val egl = GapEgl(surface)
    private val textures = GapTextures()
    private val gpu = GapGpu()
    private var feed: VideoFrameFeed? = null
    private var owner: VideoFrameFeed.Stream? = null
    private var revision = -1L
    private val budget = GapBudget()
    private var timing = GapTiming(60)
    private var previous: Sample? = null
    private var latest: Sample? = null
    private var shown: Sample? = null
    private var cached = -1L
    private var estimated = -1L
    private var samplingUntil = 0L
    private var nextOutput = 0L
    private var estimating = false
    private var motionFailed = false
    @Volatile private var closed = false
    private var direct = false
    private var predictionVisible = false
    private var lastTextureNs = Long.MIN_VALUE
    private var nextPowerCheck = 0L
    private var powerLimited = false
    private val tick = Runnable { guard { advance() } }
    private val poll = Runnable { guard { pollGpu() } }

    fun start() { worker.post {
        try {
            if (closed) return@post
            egl.open(worker) { guard { realFrame() } }
            try { gpu.open() } catch (error: RuntimeException) {
                gpu.close(); throw error
            }
            feed = VideoFrameFeed.watch(surface, egl.decoderSurface) { worker.post { guard { changed() } } }
        } catch (error: RuntimeException) {
            direct = true
            egl.close()
            Log.i(TAG, "使用解码器直出：${error.message}")
        }
        main.post { if (!closed) ready(this) }
    } }
    fun resized() { worker.post { guard {
        if (shown != null) {
            egl.size(); egl.copy(); egl.swap()
            predictionVisible = false
            previous = null; latest = null; cached = -1; estimated = -1
            gpu.reset()
        }
    } } }
    private fun changed() {
        val stream = feed?.current()
        val version = stream?.revision() ?: -1
        if (stream === owner && version == revision) return
        restore()
        owner = stream; revision = version
        previous = null; latest = null; shown = null
        cached = -1; estimated = -1; nextOutput = 0
        worker.removeCallbacks(tick)
        gpu.reset()
        predictionVisible = false
        if (stream != null) {
            timing = GapTiming(stream.fps)
            egl.input.setDefaultBufferSize(stream.width, stream.height)
        }
    }
    private fun realFrame() {
        if (closed || direct) return
        changed()
        val token = egl.latch()
        if (token == lastTextureNs) return
        lastTextureNs = token
        val stream = owner
        val frame = stream?.acquire(token)
        egl.size()
        egl.copy(); egl.swap()
        predictionVisible = false
        val now = System.nanoTime()
        frame?.presented(now)
        if (hot()) { useDirect("温度或省电策略停止补帧"); return }
        // 回执尚未配上票据的画面照常显示，但不能用猜测的 PTS 估计速度。
        worker.removeCallbacks(tick)
        if (stream == null || frame == null || !frame.identified || frame.revision != revision) {
            shown = null; previous = null; latest = null; cached = -1; estimated = -1
            gpu.reset()
            return
        }
        shown?.let { if (now - it.shown > timing.lateNs) samplingUntil = now + 1_000 * GapTiming.MS }
        val sample = Sample(frame.index, frame.ptsUs, now)
        shown = sample
        nextOutput = 0
        if (!motionFailed && budget.allowed(now, hot())) {
            val interval = if (now < samplingUntil) budget.sampleNs else GapTiming.IDLE_SAMPLE_NS
            if (latest == null || now - latest!!.shown >= interval) remember(sample, stream)
            schedule(now + timing.lateNs)
        }
    }
    private fun remember(sample: Sample, stream: VideoFrameFeed.Stream) {
        if (cached == sample.id) return
        val scale = minOf(1.0, maxOf(egl.width, egl.height).toDouble() / maxOf(stream.width, stream.height))
        val width = maxOf(1, (stream.width * scale).roundToInt())
        val height = maxOf(1, (stream.height * scale).roundToInt())
        if (textures.configure(width, height)) {
            previous = null; latest = null; gpu.reset()
        }
        textures.rotate()
        egl.copy(textures.current)
        previous = latest; latest = sample; cached = sample.id; estimated = -1
    }
    private fun advance() {
        if (closed || direct || motionFailed) return
        changed()
        val stream = owner ?: return
        val sample = shown ?: return
        val now = System.nanoTime()
        if (!budget.allowed(now, hot()) || now - sample.shown >= GapTiming.MAX_GAP_NS) {
            restore(); return
        }
        samplingUntil = now + 1_000 * GapTiming.MS
        remember(sample, stream)
        val old = previous ?: return
        val span = timing.pairNs(old.pts, sample.pts, sample.shown - old.shown)
        val expires = sample.shown + timing.windowNs(span)
        if (span == 0L || now >= expires) { restore(); return }
        try {
            if (estimating) { schedule(now + 2 * GapTiming.MS); return }
            if (estimated != sample.id) {
                gpu.estimate(textures.previous, textures.current, old.id, sample.id, span, budget.longSide)
                estimated = sample.id; estimating = true
                worker.postDelayed(poll, 2)
                schedule(System.nanoTime() + 2 * GapTiming.MS)
                return
            }
            val lead = timing.lead(now - sample.shown, span)
            if (lead <= 0) { restore(); return }
            if (now < nextOutput) { schedule(nextOutput); return }
            gpu.predict(textures.current, textures.previous, egl.target, lead)
            estimating = true
            worker.postDelayed(poll, 2)
            // 外推只画当前真帧的历史，超时结果不能再次提交。
            if (System.nanoTime() >= expires) { restore(); return }
            egl.swap()
            predictionVisible = true
            nextOutput = System.nanoTime() + budget.outputNs
            schedule(minOf(nextOutput, expires))
        } catch (error: RuntimeException) {
            motionFailed = true
            gpu.close()
            restore()
            Log.w(TAG, "运动计算不可用，保留真实纹理显示", error)
        }
    }
    private fun pollGpu() {
        if (!estimating || motionFailed) return
        try {
            val now = System.nanoTime()
            val cost = gpu.completedNs(now)
            if (cost < 0) worker.postDelayed(poll, 2)
            else {
                estimating = false; budget.completed(cost, now)
                if (budget.exhausted) useDirect("最低计算档连续超预算")
            }
        } catch (error: RuntimeException) {
            motionFailed = true; gpu.close(); restore()
            Log.w(TAG, "GPU 完成查询失败，保留真实纹理显示", error)
        }
    }
    private fun restore() {
        if (!predictionVisible) return
        egl.copy(); egl.swap(); predictionVisible = false
    }
    private fun hot(): Boolean {
        val now = System.nanoTime()
        if (now >= nextPowerCheck) {
            nextPowerCheck = now + 500 * GapTiming.MS
            powerLimited = power?.isPowerSaveMode == true ||
                (Build.VERSION.SDK_INT >= 29 && (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_MODERATE)
        }
        return powerLimited
    }
    private fun schedule(ns: Long) {
        worker.removeCallbacks(tick)
        worker.postDelayed(tick, maxOf(1, (ns - System.nanoTime() + GapTiming.MS - 1) / GapTiming.MS))
    }
    private fun guard(action: () -> Unit) {
        if (closed || direct) return
        try { action() } catch (error: RuntimeException) {
            useDirect("纹理输出失败", error)
        }
    }
    private fun useDirect(reason: String, error: RuntimeException? = null) {
        if (direct) return
        direct = true
        worker.removeCallbacks(tick); worker.removeCallbacks(poll)
        gpu.close(); textures.close(); egl.closeRendering()
        feed?.useDirectOutput { worker.post { egl.releaseInput() } }
        Log.w(TAG, "$reason，已交回解码器直出", error)
    }
    override fun close() {
        closed = true
        worker.post {
            worker.removeCallbacksAndMessages(null)
            feed?.close(); feed = null
            if (!direct) { gpu.close(); textures.close() }
            egl.close()
            thread.quitSafely()
        }
    }
    companion object { private const val TAG = "Oreach-Framegen" }
}
