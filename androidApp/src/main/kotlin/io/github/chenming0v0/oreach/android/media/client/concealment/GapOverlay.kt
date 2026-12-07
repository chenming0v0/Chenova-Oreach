// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import io.github.chenming0v0.oreach.media.client.VideoFrameFeed
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** 快照来自下层解码 Surface，补偿图绘到上层 Canvas，只在真帧短暂迟到时可见。 */
internal class GapOverlay(private val surface: Surface, private val redraw: () -> Unit) : AutoCloseable {
    private data class Sample(val frame: VideoFrameFeed.Frame, val bitmap: Bitmap)
    private data class Prediction(val stream: VideoFrameFeed.Stream, val frame: VideoFrameFeed.Frame,
        val submit: Long, val expires: Long, val bitmap: Bitmap)

    private val thread = HandlerThread("Oreach-SmoothMotion").apply { start() }
    private val worker = Handler(thread.looper)
    private val queued = AtomicBoolean()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    @Volatile private var closed = false
    @Volatile private var disabled = false
    @Volatile private var prediction: Prediction? = null
    private val feed = VideoFrameFeed.watch(surface, ::changed) { if (prediction != null) redraw() }

    private var gpu: GapGpu? = null
    private var warmed = false
    private var owner: VideoFrameFeed.Stream? = null
    private var timing = GapTiming(60)
    private var observed: VideoFrameFeed.Frame? = null
    private var estimated: VideoFrameFeed.Frame? = null
    private var attempted: VideoFrameFeed.Frame? = null
    private var previous: Sample? = null
    private var latest: Sample? = null
    private var spare: Bitmap? = null
    private var copying = false
    private var activeUntil = 0L
    private var nextOutput = 0L
    private val alarm = Runnable { update() }
    private val wake = Runnable { queued.set(false); update() }

    private fun changed() {
        if (closed || disabled) return
        if (prediction != null) redraw()
        if (queued.compareAndSet(false, true)) worker.post(wake)
    }

    private fun schedule(deadline: Long) {
        val ns = deadline - System.nanoTime()
        worker.postDelayed(alarm, maxOf(1L, (ns + GapTiming.MS - 1) / GapTiming.MS))
    }

    private fun clearPrediction() {
        if (prediction != null) {
            prediction = null
            redraw()
        }
    }

    private fun update() {
        if (closed || disabled) return
        worker.removeCallbacks(alarm)
        try { advance() } catch (error: RuntimeException) {
            disabled = true
            clearPrediction()
            gpu?.close()
            gpu = null
            Log.w("Oreach-SmoothMotion", "本次视频使用解码器直出", error)
        }
    }

    private fun advance() {
        val stream = feed.current()
        if (stream !== owner) {
            owner = stream
            previous = null
            latest = null
            spare = null
            observed = null
            estimated = null
            attempted = null
            warmed = false
            activeUntil = 0L
            nextOutput = 0L
            clearPrediction()
            if (stream != null) {
                timing = GapTiming(stream.fps)
                if (gpu == null) {
                    gpu = GapGpu()
                    gpu?.open()
                }
            }
        }
        val frame = stream?.latest() ?: return
        val now = System.nanoTime()
        if (frame !== observed) {
            observed?.let {
                if (frame.index != it.index + 1 || frame.timeNs - it.timeNs > timing.lateNs)
                    activeUntil = now + 1000 * GapTiming.MS
            }
            observed = frame
            nextOutput = 0L
            clearPrediction()
        }
        if (now >= frame.timeNs + GapTiming.MAX_GAP_NS) { clearPrediction(); return }
        val submit = stream.submittedNs()
        val due = maxOf(frame.timeNs, submit) + timing.lateNs
        val interval = if (now < activeUntil) GapTiming.ACTIVE_SAMPLE_NS else GapTiming.IDLE_SAMPLE_NS
        val last = latest
        if (!copying && attempted !== frame && (last == null || frame.timeNs - last.frame.timeNs >= interval || now >= due)) {
            if (now < frame.sampleAfterNs) { schedule(frame.sampleAfterNs); return }
            capture(stream, frame)
        }
        if (now < due) {
            clearPrediction()
            val prior = previous
            if ((!warmed || now < activeUntil) && prior != null && last?.frame === frame && estimated !== frame &&
                timing.pairNs(prior.frame.ptsUs, frame.ptsUs, frame.timeNs - prior.frame.timeNs) > 0) {
                gpu?.estimate(prior.bitmap, last.bitmap)
                estimated = frame
                warmed = true
            }
            schedule(due)
            return
        }
        val prior = previous ?: return
        if (last == null || last.frame !== frame) return
        val pairNs = timing.pairNs(prior.frame.ptsUs, frame.ptsUs, frame.timeNs - prior.frame.timeNs)
        val expires = frame.timeNs + timing.windowNs(pairNs)
        if (now >= expires) { clearPrediction(); return }
        if (now < nextOutput) { schedule(minOf(nextOutput, expires)); return }
        val engine = gpu ?: return
        if (estimated !== frame) {
            engine.estimate(prior.bitmap, last.bitmap)
            estimated = frame
        }
        val start = System.nanoTime()
        val lead = timing.lead(start - frame.timeNs, start - maxOf(frame.timeNs, submit), pairNs)
        if (lead <= 0f || !current(stream, frame, submit)) { clearPrediction(); return }
        val bitmap = engine.predict(lead)
        if (System.nanoTime() >= expires || !current(stream, frame, submit)) { clearPrediction(); return }
        prediction = Prediction(stream, frame, submit, expires, bitmap)
        redraw()
        nextOutput = start + GapTiming.OUTPUT_STEP_NS
        schedule(minOf(nextOutput, expires))
    }

    private fun current(stream: VideoFrameFeed.Stream, frame: VideoFrameFeed.Frame, submit: Long) =
        !closed && feed.current() === stream && stream.latest() === frame && stream.submittedNs() == submit

    private fun capture(stream: VideoFrameFeed.Stream, frame: VideoFrameFeed.Frame) {
        if (!surface.isValid) return
        val scale = minOf(1f, 512f / maxOf(stream.width, stream.height))
        val target = spare ?: Bitmap.createBitmap(maxOf(1, (stream.width * scale).roundToInt()),
            maxOf(1, (stream.height * scale).roundToInt()), Bitmap.Config.ARGB_8888)
        attempted = frame
        copying = true
        spare = null
        PixelCopy.request(surface, target, { result ->
            copying = false
            if (closed || disabled) return@request
            if (owner === stream && feed.current() === stream) {
                val head = stream.latest()
                if (result == PixelCopy.SUCCESS && head != null &&
                    (head === frame || head.timeNs - frame.timeNs in 0..GapTiming.ACTIVE_SAMPLE_NS)) {
                    // 跨一个显示周期完成的快照仍可作历史参考，显示叠层必须另有当前帧的快照。
                    remember(frame, target)
                } else spare = target
            }
            changed()
        }, worker)
    }

    private fun remember(frame: VideoFrameFeed.Frame, bitmap: Bitmap) {
        val last = latest
        val prior = previous
        val keepPrior = last != null && (frame.index == last.frame.index || (prior != null &&
            frame.timeNs - last.frame.timeNs < GapTiming.ACTIVE_SAMPLE_NS &&
            timing.pairNs(prior.frame.ptsUs, frame.ptsUs, frame.timeNs - prior.frame.timeNs) > 0))
        if (keepPrior) {
            spare = last.bitmap
        } else {
            spare = prior?.bitmap
            previous = last
        }
        latest = Sample(frame, bitmap)
    }

    /** 在主线程再次核验帧和时限，过期的后台结果不能盖住刚恢复的画面。 */
    fun draw(canvas: Canvas, destination: RectF) {
        val image = prediction ?: return
        if (System.nanoTime() < image.expires && current(image.stream, image.frame, image.submit))
            canvas.drawBitmap(image.bitmap, null, destination, paint)
    }

    override fun close() {
        closed = true
        feed.close()
        prediction = null
        redraw()
        worker.removeCallbacksAndMessages(null)
        worker.post { try { gpu?.close() } finally { thread.quitSafely() } }
    }
}
