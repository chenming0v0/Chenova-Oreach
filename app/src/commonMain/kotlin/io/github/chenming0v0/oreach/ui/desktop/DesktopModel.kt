// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.chenming0v0.oreach.ui.guide.GuideController
import io.github.chenming0v0.oreach.ui.guide.GuideRegistry
import io.github.chenming0v0.oreach.ui.guide.GuideScreen
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.time.Clock

/** 桌面端示例数据与交互状态，字段与原型 js/data.js、js/core.js 对齐。 */
data class DesktopServer(
    val id: String,
    val name: String,
    val url: String,
    val fp: String,
    val loggedIn: Boolean,
    val online: Boolean,
    val relay: Boolean,
    val fed: Boolean,
    val base: Int?,
)

data class DesktopDevice(
    val id: String,
    val name: String,
    val os: String,
    val online: Boolean,
    val shot: Boolean = false,
    val natHard: Boolean = false,
    val noShare: Boolean = false,
    val via: List<String>,
    val did: String,
    val seen: String? = null,
)

data class DesktopLine(
    val id: String,
    val name: String,
    val sub: String,
    val base: Int?,
    val src: String,
    val srcKey: String,
    val ok: Boolean,
    val offline: Boolean = false,
    val serverId: String? = null,
)

data class DesktopIdentity(
    val key: String,
    val kind: String,
    val label: String,
    val name: String,
    val extra: String? = null,
)

data class RecentEntry(
    val name: String,
    val deviceId: String? = null,
    val partnerId: String? = null,
    val path: String,
    val whenText: String,
)

data class FavoriteEntry(val name: String, val id: String)

data class PathInfo(
    val name: String,
    val label: String,
    val src: String,
    val stages: List<String>,
    val relayable: Boolean,
    val relayText: String,
)

data class ConnectTarget(
    val name: String,
    val deviceId: String? = null,
    val natHard: Boolean = false,
    val partnerId: String? = null,
)

data class DesktopSession(
    val name: String,
    val deviceId: String?,
    val path: PathInfo,
    val lineId: String?,
    val relay: Boolean,
    val start: Long,
    val quality: String = "超清",
    val qmode: String = "preset",
    val bitrate: Int = 20,
    val fps: Int = 60,
    val view: String = "自适应",
    val min: Boolean = false,
    val res: String = "2K",
    val volume: Int = 80,
)

data class DesktopPrefs(
    val autostart: Boolean = true,
    val nosleep: Boolean = true,
    val autoupdate: Boolean = false,
    val autoMeasure: Boolean = true,
    val autoRelay: Boolean = true,
    val lockAfter: Boolean = true,
    val mute: Boolean = false,
    val privacy: Boolean = false,
    val fpAlert: Boolean = true,
)

data class DesktopHost(val allow: Boolean = true, val id: String = "590 276 318", val code: String = "k7m2q9", val show: Boolean = false)

sealed class DesktopModal

class LoginPickModal : DesktopModal()
class LoginOfficialModal(
    var account: String = "chenming0v0",
    var password: String = "mofo-jp-2026",
    var err: String? = null,
) : DesktopModal()
class OfficialDetailModal : DesktopModal()
class LoginTsModal(
    var waiting: Boolean = false,
    var keyMode: Boolean = false,
    var key: String = "",
    var err: String? = null,
) : DesktopModal()
class TsDetailModal : DesktopModal()
class AddServerModal(
    var step: Int = 1,
    var url: String = "",
    var fp: String = "",
    var name: String = "",
    var pwd: String = "",
    var err: String? = null,
) : DesktopModal()
class ServerDetailModal(val serverId: String) : DesktopModal()
class AccountModal : DesktopModal()
class RouteModal(var measuring: Boolean = false) : DesktopModal()
class DisplayModal : DesktopModal()
class ConnectRouteModal(val deviceId: String, val mode: String, var pick: String?) : DesktopModal()
class ConnectModal(
    val target: ConnectTarget,
    val lineId: String?,
    val mode: String,
    val path: PathInfo,
    var stage: Int = 0,
    var fail: Boolean = false,
    var done: Boolean = false,
    var relay: Boolean = false,
) : DesktopModal()
class DeviceInfoModal(val deviceId: String) : DesktopModal()
class RenameModal(val deviceId: String, var value: String) : DesktopModal()
class ToolsModal(val deviceId: String) : DesktopModal()
class AppsModal(val deviceId: String, var selected: Set<String> = emptySet()) : DesktopModal()
class HowAddModal : DesktopModal()
class FavNewModal(var id: String = "", var code: String = "", var name: String = "", var err: String? = null) : DesktopModal()
class FavoritesModal : DesktopModal()
class RecentModal : DesktopModal()
class LicensesModal : DesktopModal()
class ConfirmModal(
    val title: String,
    val desc: String,
    val okText: String,
    val danger: Boolean = true,
    val onOk: () -> Unit,
) : DesktopModal()
class AssistModal(
    val id: String,
    var stage: String = "lookup",
    var code: String = "",
    var url: String = "",
    var key: String = "",
    var pick: String? = null,
    var err: String? = null,
) : DesktopModal()

enum class DesktopPopoverKind { Screen, Notice, Account, Menu, DeviceMenu, ControlCenter }

data class DesktopPopover(val kind: DesktopPopoverKind, val deviceId: String? = null)

sealed class DesktopView {
    data class Device(val id: String) : DesktopView()
    data object All : DesktopView()
    data object Assist : DesktopView()
    data object Favorites : DesktopView()
    data object Servers : DesktopView()
    data object Settings : DesktopView()
}

class DesktopModel {
    var dark by mutableStateOf(true)

    var view by mutableStateOf<DesktopView>(DesktopView.Device("d1"))

    var officialLoggedIn by mutableStateOf(true)
    var officialAccount by mutableStateOf("chenming0v0")
    var tsLoggedIn by mutableStateOf(true)
    var tsName by mutableStateOf("chenming@github")
    var tsTailnet by mutableStateOf("tail3f8c2.ts.net")
    var tsMachine by mutableStateOf("chengming-pc")

    val servers = mutableStateListOf(
        DesktopServer("nas", "chen-nas", "https://203.0.113.24:8443",
            "A1F39C2E7B40D81566EA03CF92B74E1D5C08F2A9B61E7734C9D02F8B4A16E35C", true, true, true, true, 36),
        DesktopServer("gz", "gz-vps", "https://gz.chenming.dev",
            "5E21B0C7D9A4136F8E02CC4791BD5A3E60F7182D9C4B0EA35F6D21C8B7E9A044", true, true, true, false, 47),
        DesktopServer("la", "la-relay", "https://198.51.100.7:8443",
            "0C9D4E7A21B58F36D1E0A9C47B2F6E8135D0C2A97F4B6E1D38A5C0F92E7B4D16", true, false, true, false, null),
    )

    var displayKey by mutableStateOf<String?>(null)
    var routeMode by mutableStateOf("auto")
    var routeId by mutableStateOf<String?>(null)

    val collapsedSide = mutableStateMapOf<String, Boolean>()
    val collapsedGroups = mutableStateMapOf<String, Boolean>()

    var bannerVisible by mutableStateOf(true)
    var partnerId by mutableStateOf("")
    var host by mutableStateOf(DesktopHost())
    val recent = mutableStateListOf(
        RecentEntry("CHENGMING", deviceId = "d1", path = "东京 01", whenText = "今天 09:12"),
        RecentEntry("小李的台式机", partnerId = "715 203 846", path = "官方转交 · li-home 中转", whenText = "昨天 21:40"),
        RecentEntry("老爸的电脑", partnerId = "482 913 557", path = "东京 02", whenText = "11 月 26 日"),
    )
    val favorites = mutableStateListOf(
        FavoriteEntry("老爸的电脑", "482 913 557"),
        FavoriteEntry("工作室主机", "306 559 120"),
    )

    var settingsTab by mutableStateOf("general")
    var prefs by mutableStateOf(DesktopPrefs())
    val apps = mutableStateMapOf<String, List<String>>().apply { put("d1", listOf("VS Code", "Steam")) }

    val hiddenDevices = mutableStateListOf<String>()
    val modals = mutableStateListOf<DesktopModal>()
    var popover by mutableStateOf<DesktopPopover?>(null)

    var session by mutableStateOf<DesktopSession?>(null)
    var sessionOpen by mutableStateOf(false)

    /** 被控中横幅是否展开，展示逐条远控明细。 */
    var ctlOpen by mutableStateOf(false)

    val guideTargets = GuideTargets()
    val guideRegistry = GuideRegistry(DesktopGuideSeen)
    val guideController = GuideController()
    val guideScenes = DesktopGuideScenes(this)

    /** 首次引导当前所在的一屏；远控窗口盖住外壳时切到 session。 */
    val guideScreen: GuideScreen
        get() = if (sessionOpen && session != null) GuideScreen.SESSION else when (view) {
            is DesktopView.Device -> GuideScreen.DEVICE
            DesktopView.All -> GuideScreen.ALL_DEVICES
            DesktopView.Assist -> GuideScreen.ASSIST
            DesktopView.Favorites -> GuideScreen.FAVORITES
            DesktopView.Servers -> GuideScreen.SERVERS
            DesktopView.Settings -> GuideScreen.SETTINGS
        }

    var toastMessage by mutableStateOf<String?>(null)
    var toastSeq by mutableStateOf(0)

    var nowMillis by mutableStateOf(Clock.System.now().toEpochMilliseconds())

    val devices = mutableStateListOf(
        DesktopDevice("d1", "CHENGMING", "win", true, shot = true, via = listOf("official", "ts", "server:nas"), did = "214 556 803"),
        DesktopDevice("d2", "Redmi K60", "android", true, via = listOf("ts", "official"), did = "100.88.14.6"),
        DesktopDevice("d3", "办公室电脑", "win", true, natHard = true, via = listOf("official", "server:nas"), did = "388 102 947"),
        DesktopDevice("d4", "DESKTOP-BD20AD8", "win", false, via = listOf("official"), did = "507 331 218", seen = "3 天前在线"),
        DesktopDevice("d5", "辰林手表", "android", false, noShare = true, via = listOf("ts"), did = "100.71.3.22", seen = "昨天在线"),
        DesktopDevice("d6", "联想小新 Pad Pro 12.7", "android", false, via = listOf("official", "ts"), did = "615 240 093", seen = "5 天前在线"),
    )

    val local = DesktopDevice("local", "CHEN-LAPTOP", "win", true, via = listOf(), did = "")

    val officialLineDefs = listOf(
        Triple("off-tyo1", "东京 01", 31),
        Triple("off-tyo2", "东京 02", 44),
        Triple("off-osa1", "大阪 01", 58),
    )
    val tsLineDefs = listOf(
        Triple("ts-direct", "直连优先", 41),
        Triple("ts-tok", "DERP 东京", 62),
        Triple("ts-hkg", "DERP 香港", 79),
        Triple("ts-sin", "DERP 新加坡", 136),
    )

    val localName: String get() = local.name

    fun toggleSide(key: String) { collapsedSide[key] = !(collapsedSide[key] ?: false) }
    fun toggleGroup(key: String) { collapsedGroups[key] = !(collapsedGroups[key] ?: false) }
    fun isGroupCollapsed(key: String) = collapsedGroups[key] == true

    fun lines(): List<DesktopLine> {
        val out = mutableListOf<DesktopLine>()
        officialLineDefs.forEach { (id, name, base) ->
            out += DesktopLine(id, name, "日本 · 打洞判定", base, "official", "official", officialLoggedIn)
        }
        servers.forEach { s ->
            out += DesktopLine(
                "srv-" + s.id, s.name, hostOf(s.url) + (if (s.relay) " · 打洞 + 中继" else " · 打洞"),
                s.base, "server", "server:" + s.id, s.loggedIn && s.online, !s.online, s.id,
            )
        }
        tsLineDefs.forEach { (id, name, base) ->
            val sub = if (id == "ts-direct") "WireGuard 点对点，打不通时走最近 DERP" else "Tailscale 中转"
            out += DesktopLine(id, name, sub, base, "ts", "ts", tsLoggedIn)
        }
        return out
    }

    fun line(id: String?): DesktopLine? = lines().firstOrNull { it.id == id }

    fun autoLine(filter: ((DesktopLine) -> Boolean)? = null): DesktopLine? =
        lines().filter { it.ok && (filter == null || filter(it)) }.sortedBy { it.base ?: Int.MAX_VALUE }.firstOrNull()

    fun isAuto(): Boolean {
        if (routeMode != "manual") return true
        return line(routeId)?.ok != true
    }

    fun currentLine(): DesktopLine? = if (isAuto()) autoLine() else line(routeId)

    fun lineMeta(l: DesktopLine): String = when (l.src) {
        "official" -> l.sub.substringBefore(" · ") + " · 打洞直连 · 端到端加密"
        "server" -> (if (serverOf(l.serverId)?.relay == true) "打洞优先，失败走中继" else "仅打洞") + " · 端到端加密"
        else -> (if (l.id == "ts-direct") "WireGuard 点对点" else "DERP 中转") + " · 端到端加密"
    }

    fun latOf(l: DesktopLine?): Int? = if (l == null || !l.ok || l.base == null) null else l.base
    fun level(ms: Int?): String = when {
        ms == null -> "off"
        ms <= 60 -> "good"
        ms <= 120 -> "fair"
        else -> "poor"
    }
    fun levelText(level: String): String = when (level) {
        "good" -> "流畅"; "fair" -> "一般"; "poor" -> "较差"; else -> "超时"
    }

    fun serverOf(id: String?): DesktopServer? = servers.firstOrNull { it.id == id }

    fun identities(): List<DesktopIdentity> {
        val list = mutableListOf<DesktopIdentity>()
        if (officialLoggedIn) list += DesktopIdentity("official", "official", "官方服务器", officialAccount)
        servers.filter { it.loggedIn }.forEach {
            list += DesktopIdentity("server:" + it.id, "server", "自有服务器", it.name, hostOf(it.url))
        }
        if (tsLoggedIn) list += DesktopIdentity("ts", "ts", "Tailscale", tsName, tsTailnet)
        return list
    }

    fun shownIdentity(): DesktopIdentity? {
        val ids = identities()
        return (displayKey?.let { key -> ids.firstOrNull { it.key == key } }) ?: ids.firstOrNull()
    }

    fun srcOk(key: String): Boolean = when {
        key == "official" -> officialLoggedIn
        key == "ts" -> tsLoggedIn
        else -> servers.firstOrNull { "server:" + it.id == key }?.loggedIn == true
    }

    fun visibleDevices(): List<DesktopDevice> = devices.filter { d -> d.id !in hiddenDevices && d.via.any { srcOk(it) } }

    fun renameDevice(id: String, name: String) {
        val index = devices.indexOfFirst { it.id == id }
        if (index >= 0) devices[index] = devices[index].copy(name = name.trim())
    }

    fun removeDevice(id: String) {
        hiddenDevices += id
    }

    fun hideDevice(id: String) {
        hiddenDevices += id
        popover = null
        view = DesktopView.All
        showToast("已删除设备")
    }

    fun device(id: String?): DesktopDevice? = devices.firstOrNull { it.id == id }

    fun hostOf(url: String): String =
        url.removePrefix("https://").removePrefix("http://").substringBefore("/")

    fun fpGroups(fp: String): List<String> =
        fp.filter { it.isDigit() || it.uppercaseChar() in 'A'..'F' }.uppercase().chunked(4)

    fun boundKeys(d: DesktopDevice): List<String> {
        fun order(k: String) = when {
            k == "official" -> 0
            k == "ts" -> 2
            else -> 1
        }
        return d.via.sortedBy { order(it) }
    }

    fun accountName(key: String): String = when {
        key == "official" -> officialAccount
        key == "ts" -> tsName
        else -> servers.firstOrNull { "server:" + it.id == key }?.name ?: ""
    }

    fun keyLabel(key: String): String = when {
        key == "official" -> "官方服务器"
        key == "ts" -> "Tailscale"
        else -> "自有服务器"
    }

    fun keyLogin(key: String): DesktopModal = when {
        key == "official" -> LoginOfficialModal()
        key == "ts" -> LoginTsModal()
        else -> AddServerModal()
    }

    fun reachable(d: DesktopDevice): List<DesktopLine> =
        lines().filter { it.ok && d.via.contains(it.srcKey) }.sortedBy { it.base ?: Int.MAX_VALUE }

    fun fastest(d: DesktopDevice): DesktopLine? = reachable(d).firstOrNull()

    fun defaultPick(d: DesktopDevice): String? {
        val cur = if (isAuto()) null else currentLine()
        if (cur != null && d.via.contains(cur.srcKey)) return cur.id
        return fastest(d)?.id
    }

    fun hostHome(): String? = when {
        officialLoggedIn -> "官方服务器"
        else -> servers.firstOrNull { it.loggedIn }?.name
    }

    fun myFedServer(): DesktopServer? = servers.firstOrNull { it.loggedIn && it.online && it.fed }

    fun partnerPlan(p: PartnerInfo): String {
        return if (p.home == "official") {
            if (officialLoggedIn) "official" else if (myFedServer() != null) "fed-mine" else "need-official"
        } else if (p.home == "fed" && officialLoggedIn) "fed-theirs" else "need-key"
    }

    fun controllers(d: DesktopDevice): List<DesktopSession> {
        val s = session
        return if (s != null && s.deviceId == d.id) listOf(s) else emptyList()
    }

    fun isMineControlled(d: DesktopDevice): Boolean = controllers(d).isNotEmpty()

    fun openModal(m: DesktopModal) {
        popover = null
        modals += m
    }

    /** 「重看引导」：清空已读记录，收起弹窗和菜单后立即重播当前界面。 */
    fun replayGuides() {
        closeAllModals()
        popover = null
        guideController.replay()
    }

    fun closeModal() { if (modals.isNotEmpty()) modals.removeAt(modals.lastIndex) }
    fun closeAllModals() { modals.clear() }

    fun openPopover(kind: DesktopPopoverKind, deviceId: String? = null) {
        popover = DesktopPopover(kind, deviceId)
    }

    fun showToast(msg: String) {
        toastMessage = msg
        toastSeq += 1
    }

    fun fmtId(id: String): String {
        val raw = id.filter { !it.isWhitespace() }
        return raw.chunked(3).joinToString(" ")
    }

    fun pathOf(l: DesktopLine): PathInfo {
        val stages = when (l.src) {
            "official" -> listOf("官方服务器寻址", "打洞判定", "握手与端到端加密", "")
            "server" -> listOf("服务器寻址", "打洞（打不通自动走中继）", "握手与端到端加密", "")
            else -> listOf("Tailnet 寻址", "建立 WireGuard 隧道", "握手与端到端加密", "")
        }
        return PathInfo(l.name, if (l.src == "official") "官方服务器" else if (l.src == "server") "自有服务器" else "Tailscale", l.src, stages, l.src == "server", "打洞失败，已改走中继")
    }

    fun startConnect(target: ConnectTarget, line: DesktopLine?, mode: String, path: PathInfo? = null) {
        val p = path ?: pathOf(line ?: return)
        val m = ConnectModal(target, line?.id, mode, p)
        modals += m
    }

    fun tickConnect(m: ConnectModal) {
        if (m.stage == 1 && m.target.natHard) {
            if (!m.path.relayable) {
                m.fail = true
                return
            }
            m.relay = true
        }
        m.stage += 1
        if (m.stage >= 3) {
            m.done = true
            addRecent(
                RecentEntry(
                    m.target.name,
                    deviceId = m.target.deviceId,
                    partnerId = m.target.partnerId,
                    path = if (m.relay) m.path.name + " 中转" else m.path.name,
                    whenText = "刚刚",
                ),
            )
        }
    }

    fun addRecent(entry: RecentEntry) {
        recent.removeAll { r ->
            if (entry.deviceId != null) r.deviceId == entry.deviceId else r.partnerId == entry.partnerId
        }
        recent.add(0, entry)
        while (recent.size > 8) recent.removeAt(recent.lastIndex)
    }

    fun openSession(m: ConnectModal) {
        closeAllModals()
        session = DesktopSession(
            name = m.target.name,
            deviceId = m.target.deviceId,
            path = m.path,
            lineId = m.lineId,
            relay = m.relay,
            start = nowMillis,
        )
        sessionOpen = true
    }

    fun sessionLines(): List<DesktopLine> {
        val s = session ?: return emptyList()
        val d = device(s.deviceId) ?: return emptyList()
        return lines().filter { it.ok && d.via.contains(it.srcKey) }
    }

    fun sessionLatency(): Int? {
        val s = session ?: return null
        return line(s.lineId)?.let { latOf(it) } ?: sessionLines().firstOrNull()?.let { latOf(it) } ?: 48
    }

    fun switchSessionLine(id: String) {
        val s = session ?: return
        val l = line(id) ?: return
        val d = device(s.deviceId)
        if (d?.natHard == true && l.src == "official") {
            showToast("${l.name} 打洞失败，官方线路不提供中转，保持 ${s.path.name}")
            return
        }
        val relay = d?.natHard == true && l.src == "server"
        session = s.copy(lineId = l.id, path = pathOf(l), relay = relay)
        showToast("已切换到 ${l.name}${if (relay) "（中转）" else ""}，画面没有中断")
    }

    fun minimizeSession() {
        val s = session ?: return
        session = s.copy(min = true)
        sessionOpen = false
        closeAllModals()
        popover = null
        if (s.deviceId != null && device(s.deviceId) != null) view = DesktopView.Device(s.deviceId)
        showToast("远控窗口已最小化，远控仍在进行")
    }

    fun restoreSession() {
        val s = session ?: return
        session = s.copy(min = false)
        sessionOpen = true
        popover = null
    }

    fun endSession(msg: String = "已退出远控") {
        session = null
        sessionOpen = false
        closeAllModals()
        popover = null
        showToast(msg)
    }

    fun logoutAll() {
        officialLoggedIn = false
        tsLoggedIn = false
        servers.indices.forEach { i -> servers[i] = servers[i].copy(loggedIn = false) }
        displayKey = null
        closeAllModals()
        view = DesktopView.All
        showToast("已退出全部登录")
    }

    fun removeServer(id: String) {
        servers.removeAll { it.id == id }
        if (routeId == "srv-$id") { routeMode = "auto"; routeId = null }
        closeAllModals()
        showToast("已删除服务器")
        val shown = (view as? DesktopView.Device)?.id
        if (shown != null && visibleDevices().none { it.id == shown }) view = DesktopView.All
    }

    fun bitrateOf(pos: Float): Int {
        val m = 2.0 * 250.0.pow(pos / 100.0)
        val step = when { m < 50 -> 1; m < 200 -> 5; else -> 10 }
        return (m / step).roundToInt().times(step).coerceIn(2, 500)
    }

    fun posOfBitrate(br: Int): Float =
        (100.0 * ln(br / 2.0) / ln(250.0)).toFloat().coerceIn(0f, 100f)

    fun sessionMbps(): String {
        val s = session ?: return "0.0 Mbps"
        val v = if (s.qmode == "custom") s.bitrate * (0.37 + 0.19 * 0.5) else 5.2 + 2.6 * 0.5
        return ((v * 10).toInt() / 10.0).toString() + " Mbps"
    }

    fun durationText(start: Long): String {
        val t = ((nowMillis - start).coerceAtLeast(0)) / 1000
        val h = t / 3600
        val m = (t / 60) % 60
        val s = t % 60
        return listOf(h, m, s).joinToString(":") { it.toString().padStart(2, '0') }
    }

    fun reloadNow() { nowMillis = Clock.System.now().toEpochMilliseconds() }
}

data class PartnerInfo(
    val id: String,
    val home: String,
    val name: String,
    val natHard: Boolean = false,
    val server: String = "",
    val fp: String = "",
)
