// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.ui.unit.IntOffset
import io.github.chenming0v0.oreach.domain.PresentationTimingDiagnostics
import io.github.chenming0v0.oreach.domain.VideoReceiveDiagnostics

/** 仅放采样结果；null 表示尚无该项测量，不用配置推算。RTT 必须来自当前媒体目标。 */
data class RemoteStatistics(
    val framesPerSecond: Float? = null,
    val bitrateMbps: Float? = null,
    val roundTripMs: Int? = null,
    val packetLossPercent: Float? = null,
    val resolution: String? = null,
    val transport: String? = null,
    val network: String? = null,
    val videoReceiveDiagnostics: VideoReceiveDiagnostics? = null,
    val presentationTimingDiagnostics: PresentationTimingDiagnostics? = null,
) {
    val hasSummary get() = framesPerSecond != null || bitrateMbps != null || roundTripMs != null ||
        packetLossPercent != null || resolution != null || transport != null || network != null
}

/** 宿主从真实会话和窗口状态回填；输入能力与观看授权由宿主共同裁决。 */
data class RemoteRuntimeState(
    val active: Boolean = false,
    val watchOnly: Boolean = true,
    val volumePercent: Int? = null,
    val fullscreen: Boolean = false,
    val minimized: Boolean = false,
    val stopping: Boolean = false,
    val ended: Boolean = false,
    val elapsedSeconds: Long = 0,
    val pointerCaptured: Boolean? = null,
    val error: String? = null,
    val pictureInPicture: Boolean = false,
    val inputSuspended: Boolean = false,
    val physicalKeyboardNames: List<String>? = null,
)

/** 非空回调才表示能力可用；提交请求后由宿主回填结果，不能在回调里伪造成功。 */
data class RemoteSessionActions(
    val stop: () -> Unit,
    val input: ((RemoteInputEvent) -> Unit)? = null,
    val setVolume: ((Int) -> Unit)? = null,
    val setInputEnabled: ((Boolean) -> Unit)? = null,
    val setFullscreen: ((Boolean) -> Unit)? = null,
    val setQuality: ((String) -> Unit)? = null,
    val setFps: ((Int) -> Unit)? = null,
    val setBitrate: ((Int) -> Unit)? = null,
    val setViewMode: ((String) -> Unit)? = null,
    val selectNextLine: ((String) -> Unit)? = null,
    val minimize: (() -> Unit)? = null,
    val restore: (() -> Unit)? = null,
    val enterPip: (() -> Unit)? = null,
    val maximize: (() -> Unit)? = null,
    val power: ((Boolean) -> Unit)? = null,
    val haptic: (() -> Unit)? = null,
    val surfaceOptionsAvailable: Boolean = false,
    val touchModeAvailable: Boolean = surfaceOptionsAvailable,
    val tabletModeAvailable: Boolean = surfaceOptionsAvailable,
    val rightButtonAvailable: Boolean = surfaceOptionsAvailable,
    val pinchZoomAvailable: Boolean = surfaceOptionsAvailable,
    val saveNextStream: ((io.github.chenming0v0.oreach.domain.StreamPreference, onRejected: () -> Unit) -> Unit)? = null,
    val changeCurrentStream: ((io.github.chenming0v0.oreach.domain.StreamPreference) -> Unit)? = null,
    val changeDisplay: ((String) -> Unit)? = null,
    val keyboardAvailable: Boolean = input != null,
    val textAvailable: Boolean = input != null,
    val mouseButtonsAvailable: Boolean = input != null,
    val wheelAvailable: Boolean = input != null,
    val submitTypedText: ((String, (Boolean) -> Unit) -> Unit)? = null,
    val displayOptionsAvailable: Boolean = false,
    val directImeAvailable: Boolean = false,
)

/** 原生内容必须遵守输入闸门；原生触摸和鼠标只由一个适配器发送。
 * keymap 控制3D指针时，nativePointerEnabled=false，仍保留同一个Surface。
 */
enum class RemoteDisplayMode(val label: String) { FIT("自适应"), FILL("填满画面"), ACTUAL("实际大小 1:1") }

/** 开启挖孔屏适配时，挖孔决定悬浮文字的安全起点；视频左侧实际黑边决定快捷热区宽度。 */
data class PhoneOverlayInsets(val safeTopLeft: IntOffset = IntOffset.Zero, val leftGutterPx: Int = 0)

data class RemoteSurfaceOptions(
    val nativePointerEnabled: Boolean,
    val touchMode: TouchMode,
    val tabletMode: Boolean,
    val rightButtonMode: Boolean,
    val pinchZoom: Boolean,
    /** 独立画面使用自身焦点；宿主弹层/观看/停止仍共同关闭此闸门。 */
    val independentPointerEnabled: Boolean = nativePointerEnabled,
    /** Android 3D键位请求系统捕获；宿主必须以真实系统回调确认状态。 */
    val pointerCaptureRequested: Boolean = false,
    /** 输入法页打开时请求平台把系统输入法直连到远端；不支持直连的平台保持false。 */
    val textInput: Boolean = false,
    /** 桌面相对鼠标：抓取指针、隐藏本地光标并由宿主回中。 */
    val relativeMouse: Boolean = false,
    /** 桌面文本模式：实体按键不再逐键发送，IME 提交文本走 UTF-8。 */
    val textMode: Boolean = false,
    /** 桌面系统快捷键抓取：仅由 Windows 低级键盘钩子消费 Win/Alt+Tab 等组合。 */
    val systemKeys: Boolean = false,
    val displayMode: RemoteDisplayMode = RemoteDisplayMode.FIT,
    val avoidDisplayCutout: Boolean = false,
    val nativeKeyboardEnabled: Boolean = nativePointerEnabled,
    val imeShowRequest: Int = 0,
    /** 自适应画面相对整屏中心的水平位移，取常态工具条宽度的一半，方向朝向操作区。 */
    val fitCenterOffsetPx: Float = 0f,
    val onOverlayInsetsChanged: ((PhoneOverlayInsets) -> Unit)? = null,
    /** 手机键盘从画面底部遮挡的实测高度，包含输入法上方的切换栏。 */
    val keyboardBottomInsetPx: Int = 0,
)

/** 只关闭输入和缩放，不改变媒体内容的挂载身份。 */
internal fun RemoteSurfaceOptions.forPresentation(runtime: RemoteRuntimeState): RemoteSurfaceOptions =
    if (runtime.pictureInPicture || runtime.inputSuspended) copy(
        nativePointerEnabled = false, nativeKeyboardEnabled = false, independentPointerEnabled = false, pointerCaptureRequested = false,
        rightButtonMode = false, pinchZoom = false, textInput = false,
        relativeMouse = false, textMode = false, systemKeys = false,
        displayMode = RemoteDisplayMode.FIT, avoidDisplayCutout = false, fitCenterOffsetPx = 0f,
        keyboardBottomInsetPx = 0,
    ) else this

fun remoteStatisticsLines(info: RemoteSessionInfo, runtime: RemoteRuntimeState, stats: RemoteStatistics): List<String> = listOf(
    formatRemoteDuration(runtime.elapsedSeconds),
    stats.transport ?: "传输：待采集",
    info.path.name,
    stats.framesPerSecond?.let { "${remoteDecimal(it)} fps" } ?: "帧率：待采集",
    stats.bitrateMbps?.let { "${remoteDecimal(it)} Mbps" } ?: "码率：待采集",
    stats.roundTripMs?.let { "$it ms RTT" } ?: "RTT：待测速",
    stats.packetLossPercent?.let { "${remoteDecimal(it)}% loss" } ?: "丢包：待采集",
    stats.resolution ?: "分辨率：待采集",
) + listOfNotNull(stats.network)

/** 仅供展开的会话详情面板使用；简洁浮窗继续只渲染 remoteStatisticsLines。 */
fun remoteDiagnosticLines(stats: RemoteStatistics): List<String> = buildList {
    stats.videoReceiveDiagnostics?.let { receive ->
        val durationUs = receive.windowUs
        if (durationUs > 0uL) {
            val receivedMbps = receive.receivedBytes.toDouble() * 8.0 / durationUs.toDouble()
            add("接收端短窗（${durationUs / 1000uL} ms）")
            add("视频包接收（含FEC）：${remoteDecimal(receivedMbps.toFloat())} Mbps")
            add("包：收 ${receive.receivedPackets} / 期望 ${receive.expectedPackets} / 缺失 ${receive.missingPackets}")
            add("缺失仅含已知序号区间；未覆盖的尾端丢包、整帧全丢不作推断")
            add("纠错块：恢复 ${receive.recoveredBlocks} / 完成 ${receive.completedBlocks} / 失败 ${receive.failedBlocks}；超时帧 ${receive.timedOutFrames}")
            add("乱序 ${receive.outOfOrderPackets} / 迟到 ${receive.latePackets}；窗内最长连续缺口 ${receive.longestGap}")
        }
    }
    stats.presentationTimingDiagnostics?.let { timing ->
        if (timing.windowUs > 0uL && timing.intervalCount > 0uL) {
            add("真实帧呈现间隔（${timing.windowUs / 1000uL} ms，${timing.intervalCount} 个间隔）")
            add("P50/P95/P99/最大：${timing.p50IntervalUs / 1000uL}/${timing.p95IntervalUs / 1000uL}/${timing.p99IntervalUs / 1000uL}/${timing.maxIntervalUs / 1000uL} ms")
            add("真实帧停顿 >100 ms：${timing.stallOver100Ms}；源帧序号缺口：${timing.sourceFrameIndexGaps}")
        }
    }
}

internal fun remoteDecimal(value: Float): String {
    val tenths = kotlin.math.round(value * 10).toInt()
    return "${tenths / 10}.${kotlin.math.abs(tenths % 10)}"
}
