// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.domain.StreamPreference
import kotlin.math.roundToInt

enum class RemoteSource(val label: String, val short: String) {
    OFFICIAL("官方服务器", "官方"),
    SERVER("自有服务器", "自有"),
    TAILSCALE("Tailscale", "TS"),
}

enum class RemoteLatencyTarget(val label: String) { SERVER("到服务器"), DEVICE("到设备") }
enum class RemoteMeasurementState { WAITING, READY, FAILED, EXPIRED }

data class RemoteLine(
    val id: String,
    val name: String,
    val sub: String,
    val latencyMs: Int?,
    val source: RemoteSource,
    val ok: Boolean = true,
    val offline: Boolean = false,
    val relayable: Boolean = false,
    val latencyTarget: RemoteLatencyTarget = RemoteLatencyTarget.SERVER,
    val measurementState: RemoteMeasurementState = if (latencyMs == null) RemoteMeasurementState.WAITING else RemoteMeasurementState.READY,
) {
    val measurementText: String get() = when (measurementState) {
        RemoteMeasurementState.WAITING -> "${latencyTarget.label}：待测速"
        RemoteMeasurementState.FAILED -> "${latencyTarget.label}：不可达"
        RemoteMeasurementState.EXPIRED -> "${latencyTarget.label}：已过期"
        RemoteMeasurementState.READY -> latencyMs?.let { "${latencyTarget.label} $it ms" } ?: "${latencyTarget.label}：待测速"
    }
}

data class RemotePath(
    val name: String,
    val label: String,
    val source: RemoteSource,
    val relayable: Boolean = false,
    val confirmedTransportLabel: String? = null,
) {
    internal val operationSubtitle: String get() = "${source.label} · ${confirmedTransportLabel ?: "等待实际路径"}"
}

enum class RemoteQualityMode(val label: String) {
    PRESET("预设画质"),
    CUSTOM("自定义码率"),
}

/** 一次远控会话的静态信息；运行中的开关放在 [RemoteSessionState]。 */
data class RemoteSessionInfo(
    val name: String,
    val deviceId: String? = null,
    val path: RemotePath,
    val lines: List<RemoteLine> = emptyList(),
    val lineId: String? = null,
    val relay: Boolean = false,
    val latencyMs: Int? = null,
    val fps: Int? = null,
    val quality: String? = null,
    val qualityMode: RemoteQualityMode = RemoteQualityMode.PRESET,
    val bitrateMbps: Int? = null,
    val viewMode: String = "自适应",
    val resolution: String? = null,
    val hardNat: Boolean = false,
    val streamConfiguration: io.github.chenming0v0.oreach.domain.StreamConfigurationState? = null,
    val nextLineId: String? = null,
    val display: io.github.chenming0v0.oreach.domain.MediaDisplayInfo? = null,
    val targetPlatform: String = "unknown",
) {
    val currentLatency: Int?
        get() = latencyMs

    val qualityLabel: String
        get() = if (qualityMode == RemoteQualityMode.CUSTOM) bitrateMbps?.let { "$it Mbps" } ?: "未提供配置" else quality ?: "未提供配置"
}

internal fun RemoteSessionInfo.routeMarks(line: RemoteLine): String = listOfNotNull(
    "当前在用".takeIf { line.id == lineId },
    (if (line.ok && !line.offline) "下次已选" else "下次候选已失效").takeIf { line.id == nextLineId },
).joinToString(" · ")

enum class RemotePanelPage(val title: String) {
    MAIN(""),
    LINE("线路"),
    DISPLAY("显示"),
    PERIPH("外设"),
    MORE("更多"),
    PIP("小窗模式"),
    HIDE_BAR("自动隐藏工具栏"),
    KEYMAP_SETTINGS("其他设置"),
    SYS("系统快捷操作"),
}

enum class RemoteKeyboardTab(val label: String) {
    IME("输入法"),
    SHORTCUTS("快捷键"),
    PC("电脑键盘"),
}

enum class TouchMode(val label: String) {
    TOUCH("屏幕触控"),
    POINTER("鼠标指针"),
}

enum class HideBarMode(val label: String) {
    KEYMAP("按键映射启用时隐藏"),
    ALL("全局隐藏"),
    NEVER("不隐藏"),
}

enum class RemotePref(val label: String) {
    LOCK_AFTER("远控结束后被控端自动锁屏"),
    MUTE("被控端静音运行"),
    PRIVACY("防窥：关闭被控端显示屏"),
}

private data class NextBitrateEdit(val preference: StreamPreference, val saving: Boolean = false)

@Stable
class RemoteSessionState(
    info: RemoteSessionInfo,
    actions: RemoteSessionActions,
    runtime: RemoteRuntimeState = RemoteRuntimeState(),
    statistics: RemoteStatistics = RemoteStatistics(),
    private val saveStatsOpacity: (Int) -> Unit = {},
) {
    var info by mutableStateOf(info)
        private set
    var actions by mutableStateOf(actions)
        private set
    var runtime by mutableStateOf(runtime)
        private set
    var statistics by mutableStateOf(statistics)
        private set
    var stopRequested by mutableStateOf(false)
        private set
    private var watchRequested by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)
        private set
    val watchOnly get() = runtime.watchOnly || watchRequested
    val canControl get() = runtime.active && !watchOnly && !runtime.stopping && !runtime.ended && runtime.error == null && !stopRequested
    val fullscreen get() = runtime.fullscreen
    val minimized get() = runtime.minimized
    val elapsedSeconds get() = runtime.elapsedSeconds
    val volume get() = (runtime.volumePercent ?: 0).toFloat()
    val soundOn get() = (runtime.volumePercent ?: 0) > 0
    private var statsOpacity by mutableStateOf<Int?>(null)
    private var statsOpacityDraft by mutableStateOf<Int?>(null)
    internal val keepControlSubmenuOpen get() = nextBitrateDragging || statsOpacityDraft != null
    var panelOpen by mutableStateOf(false)
    var page by mutableStateOf(RemotePanelPage.MAIN)
    internal var panelBackwards by mutableStateOf(false)
        private set
    var lineReturnPage by mutableStateOf(RemotePanelPage.MAIN)
    var keyboardTab by mutableStateOf<RemoteKeyboardTab?>(null)
    var lastKeyboardTab by mutableStateOf(RemoteKeyboardTab.IME)
    var imeShowRequest by mutableStateOf(0)
        private set
    val phoneKeyboardTabs get() = RemoteKeyboardTab.entries.filter { tab ->
        when (tab) {
            RemoteKeyboardTab.IME -> actions.textAvailable && actions.directImeAvailable
            RemoteKeyboardTab.PC, RemoteKeyboardTab.SHORTCUTS -> actions.keyboardAvailable
        }
    }
    internal var imeDraft by mutableStateOf("")
        private set
    private var imeDraftRevision = 0
    internal var imeSending by mutableStateOf(false)
        private set
    internal var exitConfirmOpen by mutableStateOf(false)
    private var nextBitrateEdit by mutableStateOf<NextBitrateEdit?>(null)
    internal val nextBitrateDraft get() = nextBitrateEdit?.preference
    internal val nextBitrateDragging get() = nextBitrateEdit?.saving == false
    internal val nextBitrateSaving get() = nextBitrateEdit?.saving == true
    var keyboardPage by mutableStateOf(0)
    var comboMode by mutableStateOf(false)
    var modifiers by mutableStateOf<List<String>>(emptyList())
    var touchMode by mutableStateOf(TouchMode.POINTER)
    private var touchModeChosen = false
    var showMouseButtons by mutableStateOf(true)
    var tabletMode by mutableStateOf(false)
    var virtualMouse by mutableStateOf(true)
    var micInQuickBar by mutableStateOf(false)
    var pipInQuickBar by mutableStateOf(true)
    var hideBar by mutableStateOf(HideBarMode.KEYMAP)
    var rightButtonMode by mutableStateOf(false)
    var relativeMouse by mutableStateOf(false)
    var textMode by mutableStateOf(false)
    var systemKeys by mutableStateOf(true)
    var qualityEditor by mutableStateOf(if (info.streamConfiguration != null && info.streamConfiguration.nextPreference.qualityPreset == null) RemoteQualityMode.CUSTOM else info.qualityMode)
    val micOn = false
    val autoPip = false
    var notchAdaptive by mutableStateOf(false)
    var displayMode by mutableStateOf(RemoteDisplayMode.FIT)
    val prefs = emptyMap<RemotePref, Boolean>()

    /** 同一会话内回填；换会话须创建新的state，防止旧统计和按键跨目标沿用。 */
    fun update(info: RemoteSessionInfo, runtime: RemoteRuntimeState, statistics: RemoteStatistics, actions: RemoteSessionActions = this.actions) {
        if (runtime.fullscreen && !this.runtime.fullscreen) {
            closePanel()
            keyboardTab = null
        }
        this.info = info
        this.runtime = runtime
        this.statistics = statistics
        this.actions = actions
        val edit = nextBitrateEdit
        // 保存成功与版本冲突都会回填真实偏好，当前流仅能读取已回填的值。
        if (edit?.saving == true && (info.streamConfiguration?.nextPreference?.revision != edit.preference.revision ||
                actions.saveNextStream == null || runtime.stopping || runtime.ended || runtime.error != null)) {
            nextBitrateEdit = null
        }
        if (runtime.watchOnly || runtime.error != null) watchRequested = false
        if (runtime.ended || runtime.error != null) stopRequested = false
    }

    internal fun statsOpacityPercent(compact: Boolean): Int = statsOpacityDraft ?: statsOpacity ?: if (compact) 80 else 100

    internal fun restoreStatsOpacity(percent: Int?) {
        if (statsOpacity == null) statsOpacity = percent
    }

    internal fun previewStatsOpacity(value: Float) {
        statsOpacityDraft = value.roundToInt().coerceIn(0, 100)
    }

    internal fun finishStatsOpacity(commit: Boolean) {
        val value = statsOpacityDraft ?: return
        statsOpacityDraft = null
        if (commit) {
            statsOpacity = value
            saveStatsOpacity(value)
        }
    }

    fun openPanel(target: RemotePanelPage = RemotePanelPage.MAIN) { panelBackwards = false; panelOpen = true; page = target; keyboardTab = null }
    fun closePanel() { panelOpen = false }
    internal fun updateDefaultTouchMode(pointerAvailable: Boolean) {
        if (!touchModeChosen) touchMode = if (pointerAvailable) TouchMode.POINTER else TouchMode.TOUCH
    }
    internal fun selectTouchMode(mode: TouchMode) {
        touchModeChosen = true
        touchMode = mode
    }
    fun navigate(target: RemotePanelPage, backward: Boolean = false) {
        if (target == RemotePanelPage.LINE && page != RemotePanelPage.LINE) lineReturnPage = page
        panelBackwards = backward
        page = target
    }
    fun backFromPage(): RemotePanelPage = when (page) {
        RemotePanelPage.LINE -> lineReturnPage
        RemotePanelPage.PIP, RemotePanelPage.HIDE_BAR -> RemotePanelPage.MORE
        else -> RemotePanelPage.MAIN
    }
    fun unavailable(label: String) { notice = "$label：当前平台不可用" }
    fun clearNotice() { notice = null }
    fun openPhoneKeyboard(preferred: RemoteKeyboardTab = lastKeyboardTab) {
        if (!canControl || minimized || runtime.inputSuspended || runtime.pictureInPicture) return
        val tabs = phoneKeyboardTabs
        val fallback = if (actions.keyboardAvailable) RemoteKeyboardTab.PC else tabs.firstOrNull()
        val tab = preferred.takeIf { it in tabs } ?: fallback ?: return
        closePanel()
        modifiers = emptyList()
        keyboardTab = tab
        lastKeyboardTab = tab
        if (tab == RemoteKeyboardTab.IME) imeShowRequest++
    }

    internal fun editImeDraft(value: String) {
        if (imeDraft != value) {
            imeDraftRevision++
            imeDraft = value
        }
    }
    internal fun sendImeDraft(onRejected: () -> Unit) {
        val send = actions.submitTypedText ?: return
        val submitted = imeDraft
        if (!canControl || minimized || runtime.inputSuspended || runtime.pictureInPicture || imeSending || submitted.isEmpty()) return
        val revision = imeDraftRevision
        imeSending = true
        send(submitted) { accepted ->
            if (accepted && imeDraftRevision == revision) editImeDraft("")
            imeSending = false
            if (!accepted) onRejected()
        }
    }
    fun requestStop() { if (!stopRequested) { stopRequested = true; actions.stop() } }
    fun requestMinimize() { actions.minimize?.invoke() ?: unavailable("最小化") }
    fun requestRestore() { actions.restore?.invoke() ?: unavailable("恢复") }
    fun requestPip() { actions.enterPip?.invoke() ?: unavailable("小窗") }
    fun toggleSound() { setVolume(if (soundOn) 0 else 100) }
    fun setVolume(percent: Int) { actions.setVolume?.invoke(percent.coerceIn(0, 100)) ?: unavailable("音量") }
    fun toggleWatch() {
        val callback = actions.setInputEnabled ?: return unavailable("输入开关")
        val enable = watchOnly
        if (!enable) watchRequested = true
        callback(enable)
    }
    fun toggleMic() = unavailable("麦克风")
    fun toggleFullscreen() {
        val setFullscreen = actions.setFullscreen ?: return unavailable("全屏")
        if (!fullscreen) closePanel()
        setFullscreen(!fullscreen)
    }
    fun togglePref(pref: RemotePref) = unavailable(pref.label)
    fun switchLine(line: RemoteLine): String? {
        if (!line.ok || line.offline) return "该线路当前不可用"
        val callback = actions.selectNextLine ?: return "当前平台不支持设置下次连接线路"
        callback(line.id)
        return null
    }
    fun saveNextStream(value: StreamPreference) {
        if (nextBitrateDraft == null) nextStreamSaver(value)?.invoke(value) {}
    }

    internal fun editNextBitrate(bitrateKbps: Int) {
        if (nextBitrateSaving) return
        val base = nextBitrateDraft ?: info.streamConfiguration?.nextPreference ?: return
        nextBitrateEdit = NextBitrateEdit(base.copy(bitrateKbps = bitrateKbps, qualityPreset = null))
    }

    internal fun finishNextBitrate(commit: Boolean): String? {
        val edit = nextBitrateEdit ?: return null
        if (edit.saving) return null
        val confirmed = info.streamConfiguration?.nextPreference
        if (!commit || edit.preference == confirmed) {
            nextBitrateEdit = null
            return null
        }
        if (confirmed != null && edit.preference.revision != confirmed.revision) {
            nextBitrateEdit = null
            notice = "配置已更新，请重新选择"
            return notice
        }
        val save = nextStreamSaver(edit.preference)
        if (save == null) {
            nextBitrateEdit = null
            return notice
        }
        clearNotice()
        val pending = edit.copy(saving = true)
        nextBitrateEdit = pending
        save(edit.preference) { if (nextBitrateEdit === pending) nextBitrateEdit = null }
        return null
    }

    private fun nextStreamSaver(value: StreamPreference): ((StreamPreference, () -> Unit) -> Unit)? {
        val configuration = info.streamConfiguration
        val save = actions.saveNextStream
        if (configuration == null || save == null) {
            unavailable("流配置")
            return null
        }
        val reason = StreamConfigurationPolicy.validatePreference(value, configuration.capability)
        if (reason != null) {
            notice = reason
            return null
        }
        return save
    }

    fun applyCurrentStream() {
        if (nextBitrateDraft != null) return
        val configuration = info.streamConfiguration ?: return unavailable("当前流配置")
        val callback = actions.changeCurrentStream ?: return unavailable("当前流切换")
        if (configuration.currentStreamRetired || configuration.currentChange?.pending == true) return
        val value = configuration.nextPreference
        val reason = StreamConfigurationPolicy.validateForStart(value, configuration.capability)
        if (reason != null) { notice = reason; return }
        callback(value)
    }
    fun setQuality(value: String) { actions.setQuality?.invoke(value) ?: unavailable("画质") }
    fun setQualityMode(mode: RemoteQualityMode) { qualityEditor = mode }
    fun setFps(value: Int) { actions.setFps?.invoke(value) ?: unavailable("帧率") }
    fun setBitrate(value: Int) { actions.setBitrate?.invoke(value.coerceIn(2, 500)) ?: unavailable("码率") }
    fun setViewMode(value: String) { actions.setViewMode?.invoke(value) ?: unavailable("画面缩放") }
}

@Composable
fun rememberRemoteSessionState(sessionKey: Any, info: RemoteSessionInfo, actions: RemoteSessionActions): RemoteSessionState =
    remember(sessionKey) { RemoteSessionState(info, actions) }

internal enum class ControlDetail { ROUTE, SECURITY, BITRATE, STREAM }

enum class ControlSection(val title: String, val icon: String) {
    DISPLAY("显示屏", "monitor"),
    QUALITY("画质", "image"),
    WINDOW("窗口", "window"),
    SOUND("声音", "volume"),
    PERIPHERALS("外设", "plug"),
    TOOLS("工具", "cube"),
    MORE("更多", "grid"),
}

@Stable
class RemoteControlCenterState {
    var expanded by mutableStateOf(false)
    var section by mutableStateOf<ControlSection?>(null)
    internal var nested by mutableStateOf<ControlDetail?>(null)
    var keyboardOpen by mutableStateOf(false)

    fun close() { nested = null; section = null; expanded = false }
}

@Composable
fun rememberRemoteControlCenterState(): RemoteControlCenterState = remember { RemoteControlCenterState() }

object RemotePalette {
    val rail = Color(0xFF0D0D10)
    val panel = Color(0xDB222226)
    val keyboard = Color(0xFF161618)
    val keyboardHead = Color(0xFF1F1F22)
    val page = Color(0xFF121214)
    val pageHead = Color(0xFF0B0B0D)
    val stage = Color(0xFF0B1230)
    val wallA = Color(0xFF152A5E)
    val wallB = Color(0xFF070B1B)
    val blue = Color(0xFF3482FF)
    val green = Color(0xFF2FC46B)
    val orange = Color(0xFFFFA31A)
    val red = Color(0xFFFF5147)
    val purple = Color(0xFF8B6CFF)
    val white = Color.White
    val white86 = Color(0xDBFFFFFF)
    val white80 = Color(0xCCFFFFFF)
    val white75 = Color(0xBFFFFFFF)
    val white70 = Color(0xB3FFFFFF)
    val white62 = Color(0x9EFFFFFF)
    val white55 = Color(0x8CFFFFFF)
    val white40 = Color(0x66FFFFFF)
    val white30 = Color(0x4DFFFFFF)
    val white20 = Color(0x33FFFFFF)
    val white14 = Color(0x24FFFFFF)
    val white10 = Color(0x1AFFFFFF)
    val white08 = Color(0x14FFFFFF)
    val white06 = Color(0x0FFFFFFF)
}
