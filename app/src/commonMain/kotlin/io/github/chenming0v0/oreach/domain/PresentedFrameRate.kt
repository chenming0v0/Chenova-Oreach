// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark

/** 已验证媒体目标的呈现采样；本地单调时钟只判断过期，帧率分母来自呈现时钟。 */
class PresentedFrameRate internal constructor(
    private val sessionId: String,
    private val target: MediaTarget,
    private val wireMediaId: ULong,
    private val frames: ULong,
    private val monotonicUs: ULong,
    private val observedAt: TimeMark,
    private val rate: Float? = null,
) {
    internal fun matches(state: MediaUiState): Boolean = state.target == target &&
        state.authorization?.sessionId == sessionId && state.authorization?.generation == target.generation &&
        state.wireMediaId == wireMediaId

    internal fun current(): Float? = rate?.takeUnless { expired() }

    internal fun sample(frames: ULong, monotonicUs: ULong, observedAt: TimeMark): PresentedFrameRate {
        // 重复快照不重新计时，避免停帧后被轮询永久续期。
        if (frames == this.frames && monotonicUs == this.monotonicUs) return this
        val nextRate = if (!expired() && frames > this.frames && monotonicUs > this.monotonicUs) {
            ((frames - this.frames).toDouble() * 1_000_000.0 / (monotonicUs - this.monotonicUs).toDouble()).toFloat()
        } else null
        return PresentedFrameRate(sessionId, target, wireMediaId, frames, monotonicUs, observedAt, nextRate)
    }

    private fun expired(): Boolean = observedAt.elapsedNow() >= 2.seconds
}

internal fun MediaUiState.samplePresentationRate(statistics: JsonObject, observedAt: TimeMark): PresentedFrameRate? {
    if (!canPresent || stopBusy || framesPresented == 0uL) return null
    val auth = authorization ?: return null
    val target = target ?: return null
    val wire = wireMediaId ?: return null
    if (auth.generation != target.generation) return null
    val monotonicUs = (statistics["last_presented_monotonic_us"] as? JsonPrimitive)
        ?.takeUnless { it.isString }?.content?.toULongOrNull() ?: return null
    val previous = presentedFrameRate?.takeIf { it.matches(this) }
    return previous?.sample(framesPresented, monotonicUs, observedAt)
        ?: PresentedFrameRate(auth.sessionId, target, wire, framesPresented, monotonicUs, observedAt)
}

internal fun MediaUiState.presentedFramesPerSecond(): Float? {
    if (!canPresent || stopBusy) return null
    return presentedFrameRate?.takeIf { it.matches(this) }?.current()
}
