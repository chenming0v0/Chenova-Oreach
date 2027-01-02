// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import kotlin.random.Random

/** 共享owner负责状态；控制器只串行执行一次真实交易，不创建第二份媒体所有权。 */
class CurrentStreamConfigurationController(
    private val owner: StreamConfigurationOwner,
    private val transport: CurrentStreamTransport,
    private val enabled: Boolean = false,
    private val requestId: () -> String = { Random.nextBytes(16).joinToString("") { it.toUByte().toString(16).padStart(2, '0') } },
    private val timeoutMillis: Long = 60_000,
    private val pollMillis: Long = 100,
    private val onDisplayChanged: suspend (MediaTarget, SessionDisplay) -> Unit = { _, _ -> },
) : StreamConfigurationPort {
    override val streamConfiguration = owner.streamConfiguration
    private val barrier = CurrentStreamInputBarrier(owner)
    override val inputBarrier: MediaInputBarrier? get() = barrier.takeIf { enabled }
    private val changeGate = Mutex()

    override suspend fun saveDevicePreference(key: String, value: StreamPreference) = owner.saveDevicePreference(key, value)

    override suspend fun saveNextStart(value: StreamPreference): StreamChangeResult = owner.saveNextStart(value)

    override suspend fun changeCurrent(target: MediaTarget, value: StreamPreference): StreamChangeResult =
        change(target, value, null)

    override suspend fun applyPreference(target: MediaTarget, value: StreamPreference): StreamChangeResult =
        change(target, value, null, preferLive = true)

    override suspend fun changeWaitingBitrate(target: MediaTarget, value: StreamPreference): StreamChangeResult {
        val before = streamConfiguration.value
        val attempt = before.attempt?.takeIf { it.target == target && !before.currentStreamRetired }
            ?: return StreamChangeResult.Unsupported("本次启动已结束")
        if (before.phase != StreamConfigurationPhase.Submitted) return StreamChangeResult.Unsupported("等待当前画面就绪")
        val start = before.startOptions ?: return StreamChangeResult.Unsupported("正在准备启动参数")
        StreamConfigurationPolicy.validate(value)?.let { return StreamChangeResult.Unsupported(it) }
        if (!changeGate.tryLock()) return StreamChangeResult.Failed("已有画质调整正在处理")
        try {
            if (!supportsLiveBitrate(attempt, target)) return StreamChangeResult.Unsupported("码率将在画面就绪后应用")
            val options = start.copy(bitrateKbps = value.bitrateKbps.toUInt())
            val key = CurrentStreamKey(attempt, target, requestId(), 1uL, null)
            val result = withTimeoutOrNull(7_000) {
                requestLiveBitrate(transport, CurrentStreamSubmission(key, options), pollMillis)
                    ?: StreamChangeResult.Unsupported("码率将在画面就绪后应用")
            } ?: StreamChangeResult.Failed("等待编码器确认码率超时")
            if (result == StreamChangeResult.AppliedInPlace) {
                val preset = value.qualityPreset.takeIf { value.mode == StreamMode(start.width, start.height, start.fps) }
                val active = value.copy(width = start.width, height = start.height, fps = start.fps, qualityPreset = preset)
                check(owner.acceptedWaitingBitrate(key, active)) { "本次启动的码率回执已过期" }
            }
            return result
        } finally { changeGate.unlock() }
    }

    override suspend fun changeDisplay(target: MediaTarget, id: String): StreamChangeResult =
        change(target, null, id)

    suspend fun supportsLiveBitrate(attempt: StreamAttemptKey, target: MediaTarget): Boolean = try {
        enabled && transport.request("media.bitrate.capability", CurrentStreamRequests.status(attempt, target)) == "true"
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    suspend fun loadDisplays(target: MediaTarget) {
        if (!enabled) return
        val attempt = streamConfiguration.value.currentStream?.takeIf { it.target == target }?.attempt ?: return
        try {
            repeat(5) { index ->
                if (streamConfiguration.value.currentStream?.attempt != attempt || streamConfiguration.value.currentStreamRetired) return
                readDisplays(attempt, target)?.let {
                    owner.publishDisplays(attempt, target, it)
                    return
                }
                if (index < 4) delay(150)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 旧版引擎没有显示器清单入口。
        }
    }

    private suspend fun readDisplays(attempt: StreamAttemptKey, target: MediaTarget): SessionDisplays? =
        SessionDisplays.parse(transport.request(CurrentStreamRequests.displayListOperation, CurrentStreamRequests.status(attempt, target)))

    private suspend fun change(target: MediaTarget, value: StreamPreference?, displayId: String?, preferLive: Boolean = false): StreamChangeResult {
        if (!enabled) return StreamChangeResult.Unsupported("当前平台尚未开放当前流切换，可保存用于下次连接")
        val before = streamConfiguration.value
        val attached = before.currentStream
            ?: return StreamChangeResult.Unsupported("当前流尚未取得可切换的会话信息")
        if (before.currentStreamRetired || attached.target != target || before.currentChange?.pending == true)
            return StreamChangeResult.Failed("当前流已变化或已有切换请求")
        if (displayId != null && attached.displays?.canSelect(displayId) != true)
            return StreamChangeResult.Unsupported("所选显示器当前不可用")
        val currentOptions = attached.options ?: return StreamChangeResult.Unsupported("当前流缺少完整启动参数")
        value?.let { StreamConfigurationPolicy.validate(it) }?.let { return StreamChangeResult.Unsupported(it) }
        val display = if (displayId == null) attached.displays?.active else attached.displays?.displays?.find { it.id == displayId }
        val size = when {
            display != null -> StreamResolution(display.width, display.height)
            displayId == SessionDisplays.SuperScreenId -> StreamResolution.compatibility
            else -> StreamResolution(currentOptions.width, currentOptions.height)
        }
        val requested = value ?: StreamPreference(fps = currentOptions.fps, bitrateKbps = currentOptions.bitrateKbps.toInt(),
            qualityPreset = attached.qualityPreset)
        if (requested.codec != null && requested.codec != currentOptions.codec)
            return StreamChangeResult.Unsupported("当前流不支持切换编码格式")
        val resolved = StreamConfigurationPolicy.resolve(requested.copy(codec = currentOptions.codec), size, before.capability)
        StreamConfigurationPolicy.validateForStart(resolved, before.capability)?.let { return StreamChangeResult.Unsupported(it) }
        val options = currentOptions.changed(resolved) ?: return StreamChangeResult.Unsupported("无法应用当前画质配置")
        val frozen = CurrentStreamSubmission(CurrentStreamKey(attached.attempt, target, requestId(), attached.streamRevision, null), options, displayId)
        if (!changeGate.tryLock()) return StreamChangeResult.Failed("已有流切换请求正在处理")
        var submission: CurrentStreamSubmission? = null
        var paused: InputPauseToken? = null
        var releaseAttempted = false
        var changeSent = false
        try {
            return withTimeoutOrNull(timeoutMillis) {
                if (preferLive && currentOptions.copy(bitrateKbps = options.bitrateKbps) == options) {
                    if (options != currentOptions && attached.liveBitrate) {
                        requestLiveBitrate(transport, frozen, pollMillis)?.let { result ->
                            if (result != StreamChangeResult.AppliedInPlace) return@withTimeoutOrNull result
                            check(owner.acceptedLiveBitrate(attached, options, resolved.qualityPreset)) { "码率回执所属的流已变化" }
                            return@withTimeoutOrNull result
                        }
                    } else if (options == currentOptions) {
                        check(owner.acceptedLiveBitrate(attached, options, resolved.qualityPreset)) { "当前流已变化" }
                        return@withTimeoutOrNull StreamChangeResult.AppliedInPlace
                    }
                }
                val capability = CurrentStreamStatus.parse(transport.request(CurrentStreamRequests.statusOperation,
                    CurrentStreamRequests.status(frozen.key.attempt, target)))
                check(capability.sessionId == frozen.key.attempt.sessionId && capability.target == target && owns(frozen.key)) {
                    "当前流能力属于其他会话"
                }
                if (!capability.capability.canChangeCurrent) return@withTimeoutOrNull StreamChangeResult.Unsupported(
                    capability.capability.reason ?: "当前会话不支持流切换")
                check(capability.streamRevision == frozen.key.fromStreamRevision && capability.currentStreamUsable) { "当前流代次已变化" }
                submission = owner.beginChange(target, resolved, frozen.key.requestId, attached, displayId)
                check(submission == frozen) { "等待能力期间当前流已变化" }
                paused = barrier.pause(target)
                check(owns(frozen.key) && !streamConfiguration.value.currentStreamRetired) { "当前流已停止" }
                releaseAttempted = true
                releaseInput(target)
                check(owns(frozen.key) && !streamConfiguration.value.currentStreamRetired) { "释放输入期间当前流已停止" }
                changeSent = true
                var raw = if (displayId == null) {
                    transport.request(CurrentStreamRequests.changeOperation, CurrentStreamRequests.change(frozen))
                } else {
                    transport.request(CurrentStreamRequests.displayChangeOperation, CurrentStreamRequests.displayChange(frozen))
                }
                while (true) {
                    val status = CurrentStreamStatus.parse(raw, frozen)
                    check(owner.observeChange(frozen.key, status)) { "流切换回复已过期或回执不匹配" }
                    if (status.outcome != CurrentStreamOutcome.Pending) {
                        if (displayId != null && status.outcome == CurrentStreamOutcome.Applied) {
                            val displays = readDisplays(frozen.key.attempt, target)
                            check(displays?.selectedId == displayId && owns(frozen.key)) { "未取得已切换的显示器" }
                            onDisplayChanged(target, requireNotNull(displays).active)
                            check(owner.publishDisplays(frozen.key.attempt, target, displays)) { "切屏后会话已失效" }
                        }
                        if (status.currentStreamUsable) barrier.resume(requireNotNull(paused))
                        else stopOriginal(frozen.key)
                        return@withTimeoutOrNull StreamChangeResult.Current(status.result())
                    }
                    delay(pollMillis)
                    check(owns(frozen.key) && !streamConfiguration.value.currentStreamRetired) { "流切换期间会话已停止" }
                    raw = transport.request(CurrentStreamRequests.statusOperation,
                        CurrentStreamRequests.status(frozen.key.attempt, target, frozen.key.requestId))
                }
                @Suppress("UNREACHABLE_CODE")
                error("流切换未返回终态")
            } ?: run {
                finishFailure(submission, paused, releaseAttempted || changeSent, "流切换等待超时")
                StreamChangeResult.Failed("流切换等待超时")
            }
        } catch (error: CancellationException) {
            finishFailure(submission, paused, releaseAttempted || changeSent, "流切换操作已取消")
            throw error
        } catch (error: Exception) {
            val reason = error.message?.takeIf { it.isNotBlank() } ?: "流切换请求或回执无效"
            finishFailure(submission, paused, releaseAttempted || changeSent, reason)
            return StreamChangeResult.Failed(reason)
        } finally {
            changeGate.unlock()
        }
    }

    private fun owns(key: CurrentStreamKey): Boolean {
        val current = streamConfiguration.value
        val attempt = current.attempt ?: return false
        return current.phase != StreamConfigurationPhase.Closed && attempt.sessionId == key.attempt.sessionId &&
            attempt.authorizationGeneration == key.attempt.authorizationGeneration &&
            attempt.attemptRevision == key.attempt.attemptRevision && attempt.target == key.target
    }

    private suspend fun finishFailure(submission: CurrentStreamSubmission?, token: InputPauseToken?, mustStop: Boolean, reason: String) {
        if (submission == null) return
        owner.failCurrentChange(submission.key, reason, mustStop)
        if (mustStop) stopOriginal(submission.key) else token?.let(barrier::resume)
    }

    private suspend fun stopOriginal(key: CurrentStreamKey) {
        if (!owns(key)) return
        owner.retireCurrent(key.attempt)
        withContext(NonCancellable) {
            // 只请求原目标停止；平台原有观察与重试链负责真实join和资源回收。
            try { withTimeout(5_000) { transport.request("media.stop", key.target.payload().toString()) } }
            catch (_: Exception) { owner.currentStopFailed(key) }
        }
    }

    private suspend fun releaseInput(target: MediaTarget) {
        val payload = JsonObject(target.payload() + ("events" to buildJsonArray {
            add(buildJsonObject { put("kind", "release_all") })
        }))
        val result = Json.parseToJsonElement(transport.request("media.input", payload.toString())).jsonObject
        check(result["schema_version"]?.jsonPrimitive?.intOrNull == 1 &&
            result["accepted_count"]?.jsonPrimitive?.intOrNull == 1) { "输入释放未被完整接收" }
    }
}
