// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

enum class RemoteSource(val label: String, val short: String) {
    OFFICIAL("官方服务器", "官方"),
    SERVER("自有服务器", "自有"),
    TAILSCALE("Tailscale", "TS"),
}

data class RemoteLine(
    val id: String,
    val name: String,
    val sub: String,
    val latencyMs: Int?,
    val source: RemoteSource,
    val ok: Boolean = true,
    val offline: Boolean = false,
    val relayable: Boolean = false,
)

data class RemotePath(
    val name: String,
    val label: String,
    val source: RemoteSource,
    val relayable: Boolean = false,
)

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
    val latencyMs: Int = 32,
    val fps: Int = 60,
    val quality: String = "超清",
    val qualityMode: RemoteQualityMode = RemoteQualityMode.PRESET,
    val bitrateMbps: Int = 20,
    val viewMode: String = "自适应",
    val resolution: String = "1080P",
    val hardNat: Boolean = false,
) {
    val currentLatency: Int
        get() = lines.firstOrNull { it.id == lineId }?.latencyMs ?: latencyMs

    val qualityLabel: String
        get() = if (qualityMode == RemoteQualityMode.CUSTOM) "$bitrateMbps Mbps" else quality

    companion object {
        /**
         * 与原型示例数据一致的默认会话，方便桌面端 / 手机端直接预览。
         * 正式连接后由宿主替换成真实信息。
         */
        fun sample(): RemoteSessionInfo = RemoteSessionInfo(
            name = "CHENGMING",
            deviceId = "d1",
            path = RemotePath("东京 01", "日本 · 打洞判定", RemoteSource.OFFICIAL),
            lines = listOf(
                RemoteLine("off-tyo1", "东京 01", "日本 · 打洞判定", 31, RemoteSource.OFFICIAL),
                RemoteLine("off-tyo2", "东京 02", "日本 · 打洞判定", 44, RemoteSource.OFFICIAL),
                RemoteLine("srv-nas", "chen-nas", "203.0.113.24:8443 · 打洞 + 中继", 36, RemoteSource.SERVER, relayable = true),
                RemoteLine("ts-direct", "直连优先", "WireGuard 点对点，打不通时走最近 DERP", 41, RemoteSource.TAILSCALE, relayable = true),
            ),
            lineId = "off-tyo1",
            relay = false,
            latencyMs = 31,
            fps = 60,
            quality = "超清",
            qualityMode = RemoteQualityMode.PRESET,
            bitrateMbps = 20,
            viewMode = "自适应",
            resolution = "1080P",
        )
    }
}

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

@Stable
class RemoteSessionState(
    info: RemoteSessionInfo = RemoteSessionInfo.sample(),
) {
    var info by mutableStateOf(info)
    var elapsedSeconds by mutableStateOf(0L)

    var panelOpen by mutableStateOf(false)
    var page by mutableStateOf(RemotePanelPage.MAIN)
    var lineReturnPage by mutableStateOf(RemotePanelPage.MAIN)

    var keyboardTab by mutableStateOf<RemoteKeyboardTab?>(null)
    var keyboardPage by mutableStateOf(0)
    var comboMode by mutableStateOf(false)
    var modifiers by mutableStateOf<List<String>>(emptyList())

    var touchMode by mutableStateOf(TouchMode.TOUCH)
    var showMouseButtons by mutableStateOf(true)
    var tabletMode by mutableStateOf(false)
    var virtualMouse by mutableStateOf(true)
    var soundOn by mutableStateOf(true)
    var watchOnly by mutableStateOf(false)
    var fullscreen by mutableStateOf(false)
    var notchAdaptive by mutableStateOf(false)
    var micOn by mutableStateOf(false)
    var micInQuickBar by mutableStateOf(false)
    var pipInQuickBar by mutableStateOf(true)
    var autoPip by mutableStateOf(false)
    var hideBar by mutableStateOf(HideBarMode.KEYMAP)
    var rightButtonMode by mutableStateOf(false)
    var taskView by mutableStateOf(false)
    var operationGuideStep by mutableStateOf(0)
    var echo by mutableStateOf("")
    var echoSeq by mutableStateOf(0)
    var volume by mutableStateOf(80f)
    var minimized by mutableStateOf(false)
    var prefs by mutableStateOf(
        mapOf(
            RemotePref.LOCK_AFTER to false,
            RemotePref.MUTE to false,
            RemotePref.PRIVACY to false,
        ),
    )

    fun openPanel(target: RemotePanelPage = RemotePanelPage.MAIN) {
        panelOpen = true
        page = target
        keyboardTab = null
    }

    fun closePanel() {
        panelOpen = false
    }

    fun navigate(target: RemotePanelPage) {
        if (target == RemotePanelPage.LINE && page != RemotePanelPage.LINE) lineReturnPage = page
        page = target
    }

    fun backFromPage(): RemotePanelPage = when (page) {
        RemotePanelPage.LINE -> lineReturnPage
        RemotePanelPage.PIP, RemotePanelPage.HIDE_BAR -> RemotePanelPage.MORE
        RemotePanelPage.MAIN -> RemotePanelPage.MAIN
        else -> RemotePanelPage.MAIN
    }

    fun toggleSound() {
        soundOn = !soundOn
    }

    fun toggleWatch() {
        watchOnly = !watchOnly
    }

    fun toggleMic() {
        micOn = !micOn
    }

    fun toggleFullscreen() {
        fullscreen = !fullscreen
        if (fullscreen) panelOpen = false
    }

    fun togglePref(pref: RemotePref) {
        prefs = prefs + (pref to !(prefs[pref] ?: false))
    }

    fun showEcho(text: String) {
        echo = text
        echoSeq++
    }

    /**
     * 切换线路。返回提示文案；返回 null 表示这次切换被拒绝。
     * 与原型一致：打洞困难且走官方线路会失败，因为官方不中转。
     */
    fun switchLine(line: RemoteLine): String? {
        val current = info
        if (current.hardNat && line.source == RemoteSource.OFFICIAL) {
            return "${line.name} 打洞失败，官方线路不提供中转，保持 ${current.path.name}"
        }
        val relay = current.hardNat && line.source == RemoteSource.SERVER
        val path = when (line.source) {
            RemoteSource.OFFICIAL -> RemotePath(line.name, "官方 · 打洞直连", line.source)
            RemoteSource.SERVER -> RemotePath(line.name, line.sub, line.source, relayable = true)
            RemoteSource.TAILSCALE -> RemotePath(line.name, line.sub, line.source, relayable = true)
        }
        info = current.copy(
            lineId = line.id,
            path = path,
            relay = relay || current.relay && line.source != RemoteSource.OFFICIAL,
            latencyMs = line.latencyMs ?: current.latencyMs,
        )
        return "已切换到 ${line.name}${if (info.relay) "（中转）" else ""}，画面没有中断"
    }

    fun setRelay(relay: Boolean) {
        info = info.copy(relay = relay)
    }

    fun setQuality(quality: String) {
        info = info.copy(quality = quality, qualityMode = RemoteQualityMode.PRESET)
    }

    fun setQualityMode(mode: RemoteQualityMode) {
        info = info.copy(qualityMode = mode)
    }

    fun setFps(fps: Int) {
        info = info.copy(fps = fps)
    }

    fun setBitrate(mbps: Int) {
        info = info.copy(bitrateMbps = mbps.coerceIn(2, 500), qualityMode = RemoteQualityMode.CUSTOM)
    }

    fun setViewMode(mode: String) {
        info = info.copy(viewMode = mode)
    }

    val toolbarHidden: Boolean
        get() = hideBar == HideBarMode.ALL

    val estimatedTrafficMb: Int
        get() {
            val mbps = if (info.qualityMode == RemoteQualityMode.CUSTOM) {
                info.bitrateMbps
            } else {
                when (info.quality) {
                    "自动" -> 10
                    "高清" -> 8
                    "超清" -> 14
                    "原画" -> 30
                    else -> 14
                }
            }
            val fpsFactor = when (info.fps) {
                30 -> 0.75f
                60 -> 1f
                90 -> 1.2f
                144 -> 1.45f
                else -> 1f
            }
            return ((mbps * 60f / 8f) * fpsFactor).toInt()
        }

    val estimatedTrafficText: String
        get() = if (estimatedTrafficMb < 1000) {
            "$estimatedTrafficMb MB"
        } else {
            val tenths = estimatedTrafficMb / 100
            "${tenths / 10}.${tenths % 10} GB"
        }
}

@Composable
fun rememberRemoteSessionState(info: RemoteSessionInfo = RemoteSessionInfo.sample()): RemoteSessionState =
    remember { RemoteSessionState(info) }

enum class ControlSection(val title: String, val icon: String) {
    ROUTE("线路", "route"),
    QUALITY("画质", "image"),
    WINDOW("窗口", "window"),
    SOUND("声音", "volume"),
    SECURITY("安全", "shield"),
    TOOLS("工具", "cube"),
}

@Stable
class RemoteControlCenterState {
    var expanded by mutableStateOf(false)
    var section by mutableStateOf<ControlSection?>(null)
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
