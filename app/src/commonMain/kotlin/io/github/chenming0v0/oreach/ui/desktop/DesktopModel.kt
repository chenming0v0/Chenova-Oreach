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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*

/** 桌面端页面字段；真实数据由共享运行时投影。 */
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
    val profileId: String? = null,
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
    val latencyLabel: String = "待测速",
    val targetDeviceId: String? = null,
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
    val mode: UiSessionMode = UiSessionMode.Control,
    val sessionId: String? = null,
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

data class DesktopHost(val allow: Boolean = false, val id: String = "", val code: String = "", val show: Boolean = false)

sealed class DesktopModal

class LoginPickModal : DesktopModal()
class LoginOfficialModal(
    account: String = "",
    password: String = "",
    err: String? = null,
) : DesktopModal() {
    var account by mutableStateOf(account)
    var password by mutableStateOf(password)
    var err by mutableStateOf(err)
}
class OfficialDetailModal : DesktopModal()
class LoginTsModal(
    waiting: Boolean = false,
    keyMode: Boolean = false,
    key: String = "",
    err: String? = null,
) : DesktopModal() {
    var waiting by mutableStateOf(waiting)
    var keyMode by mutableStateOf(keyMode)
    var key by mutableStateOf(key)
    var err by mutableStateOf(err)
}
class TsDetailModal : DesktopModal()
class AddServerModal(
    step: Int = 1,
    url: String = "",
    fp: String = "",
    name: String = "",
    pwd: String = "",
    err: String? = null,
) : DesktopModal() {
    var step by mutableStateOf(step)
    var url by mutableStateOf(url)
    var fp by mutableStateOf(fp)
    var name by mutableStateOf(name)
    var pwd by mutableStateOf(pwd)
    var err by mutableStateOf(err)
}
class ServerDetailModal(val serverId: String) : DesktopModal()
class AccountModal : DesktopModal()
class RouteModal(measuring: Boolean = false) : DesktopModal() {
    var measuring by mutableStateOf(measuring)
}
class DisplayModal : DesktopModal()
class ConnectRouteModal(val deviceId: String, val mode: String, pick: String?) : DesktopModal() {
    var pick by mutableStateOf(pick)
}
class ConnectModal(
    val target: ConnectTarget,
    val lineId: String?,
    val mode: String,
    val path: PathInfo,
    stage: Int = 0,
    fail: Boolean = false,
    done: Boolean = false,
    relay: Boolean = false,
) : DesktopModal() {
    var stage by mutableStateOf(stage)
    var fail by mutableStateOf(fail)
    var done by mutableStateOf(done)
    var relay by mutableStateOf(relay)
}
class DeviceInfoModal(val deviceId: String) : DesktopModal()
class RenameModal(val deviceId: String, value: String) : DesktopModal() {
    var value by mutableStateOf(value)
}
class ToolsModal(val deviceId: String) : DesktopModal()
class AppsModal(val deviceId: String, selected: Set<String> = emptySet()) : DesktopModal() {
    var selected by mutableStateOf(selected)
}
class HowAddModal : DesktopModal()
class FavNewModal(id: String = "", code: String = "", name: String = "", err: String? = null) : DesktopModal() {
    var id by mutableStateOf(id)
    var code by mutableStateOf(code)
    var name by mutableStateOf(name)
    var err by mutableStateOf(err)
}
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
    stage: String = "lookup",
    code: String = "",
    url: String = "",
    key: String = "",
    pick: String? = null,
    err: String? = null,
) : DesktopModal() {
    var stage by mutableStateOf(stage)
    var code by mutableStateOf(code)
    var url by mutableStateOf(url)
    var key by mutableStateOf(key)
    var pick by mutableStateOf(pick)
    var err by mutableStateOf(err)
}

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

class DesktopModel(private val scope: CoroutineScope? = null, val actions: UiActions? = null, preview: UiSnapshot? = null) {
    var snapshot by mutableStateOf(preview?.also { require(it.preview) } ?: UiSnapshot())
        private set
    var systemDark by mutableStateOf(true)
    var dark: Boolean
        get() = when (snapshot.theme) { ThemeMode.Dark -> true; ThemeMode.Light -> false; ThemeMode.System -> systemDark }
        set(value) { perform(UiAction.SetTheme(if (value) ThemeMode.Dark else ThemeMode.Light)) }
    var view by mutableStateOf<DesktopView>(DesktopView.All)
    var officialLoggedIn: Boolean
        get() = snapshot.orderedIdentities().any { it.source == IdentitySource.Official }
        set(value) { if (!value) snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }?.let { perform(UiAction.Logout(it.id)) }
            else unsupported("请使用账号登录动作") }
    var officialAccount: String
        get() = snapshot.orderedIdentities().firstOrNull { it.source == IdentitySource.Official }?.username.orEmpty()
        set(value) { }
    var tsLoggedIn: Boolean
        get() = snapshot.tailscale.loggedIn
        set(value) { if (!value) perform(UiAction.LogoutTailscale) else unsupported("请使用 Tailscale 授权动作") }
    val tsName get() = snapshot.tailscale.displayName
    val tsTailnet get() = snapshot.tailscale.backendState
    val tsMachine get() = snapshot.account.localDevice?.name.orEmpty()
    val servers: MutableList<DesktopServer> get() = snapshot.desktopServers().toMutableList()
    var displayKey: String?
        get() = snapshot.account.pinnedIdentityId
        set(value) { perform(UiAction.PinIdentity(value)) }
    var routeMode: String
        get() = if (snapshot.connection.routes.selectedId == null) "auto" else "manual"
        set(value) { if (value == "auto") perform(UiAction.SelectRoute(null)) }
    var routeId: String?
        get() = snapshot.connection.routes.selectedId
        set(value) { perform(UiAction.SelectRoute(value)) }
    val collapsedSide = mutableStateMapOf<String, Boolean>()
    val collapsedGroups = mutableStateMapOf<String, Boolean>()
    var bannerVisible by mutableStateOf(true)
    var partnerId by mutableStateOf("")
    private var hostShown by mutableStateOf(false)
    var host: DesktopHost
        get() = snapshot.hostProfile().let { profile -> DesktopHost(
            allow = profile?.listeningAt(snapshot.nowMillis / 1000) == true, id = profile?.deviceId.orEmpty(), show = hostShown) }
        set(value) {
            hostShown = value.show
            if (value.allow != host.allow) snapshot.hostProfile()?.let { perform(UiAction.Listen(it.profileId, value.allow)) }
                ?: unsupported("请先登录并注册本机")
        }
    val recent: MutableList<RecentEntry> get() = snapshot.library.devices.filter { it.lastConnectedAt != null }.map {
        RecentEntry(it.name, deviceId = it.trustKey, path = snapshot.sourceKey(it.profileId), whenText = "最近连接")
    }.toMutableList()
    val favorites: MutableList<FavoriteEntry> get() = snapshot.library.devices.filter { it.favorite }.map { FavoriteEntry(it.name, it.trustKey) }.toMutableList()
    var settingsTab by mutableStateOf("general")
    var prefs: DesktopPrefs
        get() = DesktopPrefs(autostart = false, nosleep = false, autoMeasure = false, autoRelay = false, lockAfter = false)
        set(value) { unsupported("此平台设置") }
    val apps = mutableStateMapOf<String, List<String>>()
    val hiddenDevices = mutableStateListOf<String>()
    val modals = mutableStateListOf<DesktopModal>()
    var popover by mutableStateOf<DesktopPopover?>(null)
    var session by mutableStateOf<DesktopSession?>(null)
    var sessionOpen by mutableStateOf(false)
    var ctlOpen by mutableStateOf(false)
    val guideTargets = GuideTargets()
    val guideRegistry = GuideRegistry(DesktopGuideSeen)
    val guideController = GuideController()
    val guideScenes = DesktopGuideScenes(this)
    val guideScreen: GuideScreen
        get() = if (sessionOpen && session != null) GuideScreen.SESSION else when (view) {
            is DesktopView.Device -> GuideScreen.DEVICE; DesktopView.All -> GuideScreen.ALL_DEVICES
            DesktopView.Assist -> GuideScreen.ASSIST; DesktopView.Favorites -> GuideScreen.FAVORITES
            DesktopView.Servers -> GuideScreen.SERVERS; DesktopView.Settings -> GuideScreen.SETTINGS
        }
    var toastMessage by mutableStateOf<String?>(null)
    var toastSeq by mutableStateOf(0)
    var nowMillis by mutableStateOf(Clock.System.now().toEpochMilliseconds())
    val devices: MutableList<DesktopDevice> get() = snapshot.desktopDevices().toMutableList()
    val local get() = DesktopDevice("local", snapshot.account.localDevice?.name ?: "本机", "win",
        snapshot.connection.info != null, via = emptyList(), did = snapshot.connection.info?.deviceId.orEmpty())
    val localName get() = local.name
    val officialLineDefs get() = lines().filter { it.src == "official" }.map { Triple(it.id, it.name, it.base) }
    val tsLineDefs get() = lines().filter { it.src == "ts" }.map { Triple(it.id, it.name, it.base) }

    fun perform(action: UiAction, onResult: (UiResult) -> Unit = {}) {
        val activeScope = scope
        if (activeScope == null || actions == null) { val result = UiResult.Unavailable("当前页面未连接运行时"); showToast(result.reason); onResult(result); return }
        activeScope.launch { val result = actions.dispatch(action); showToast(result.message()); onResult(result) }
    }
    fun applySnapshot(value: UiSnapshot) {
        snapshot = value
        modals.filterIsInstance<ConnectRouteModal>().forEach { picker ->
            if (picker.pick == null) picker.pick = device(picker.deviceId)?.let(::defaultPick)
        }
        modals.filterIsInstance<ConnectModal>().forEach { tickConnect(it) }
        val auth = value.media.authorization
        if (value.liveClient && auth != null) {
            val target = value.projectDevices().firstOrNull { it.device.id == auth.peerDeviceId &&
                it.device.profileId == (if (auth.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else auth.profileId) }
            val old = session?.takeIf { it.sessionId == auth.sessionId }
            val route = line(auth.routeId)
            session = DesktopSession(target?.device?.name ?: auth.peerDeviceId, target?.key,
                route?.let(::pathOf) ?: PathInfo(value.connection.activeRouteName.orEmpty(), "实际会话", "", emptyList(), false, ""),
                auth.routeId, value.connection.activePath?.contains("relay", true) == true, old?.start ?: value.nowMillis,
                min = old?.min ?: false, volume = value.media.platform.volume, mode = value.mode, sessionId = auth.sessionId)
            if (old == null) { sessionOpen = true; modals.removeAll { it is ConnectModal } }
        } else if (!value.media.retainsResources) { session = null; sessionOpen = false }
    }
    fun toggleSide(key: String) { collapsedSide[key] = !(collapsedSide[key] ?: false) }
    fun toggleGroup(key: String) { collapsedGroups[key] = !(collapsedGroups[key] ?: false) }
    fun isGroupCollapsed(key: String) = collapsedGroups[key] == true
    fun lines(): List<DesktopLine> = snapshot.desktopLines()
    fun line(id: String?): DesktopLine? = lines().firstOrNull { it.id == id }
    fun autoLine(filter: ((DesktopLine) -> Boolean)? = null): DesktopLine? = lines().firstOrNull { it.ok && (filter == null || filter(it)) }
    fun isAuto() = snapshot.connection.routes.selectedId == null
    fun currentLine(): DesktopLine? = snapshot.connection.routes.effective(snapshot.connection.routeTarget, snapshot.nowMillis)?.let { line(it.id) }
    fun lineMeta(l: DesktopLine): String = "${l.sub} · ${l.latencyLabel}"
    fun latOf(l: DesktopLine?): Int? = l?.base
    fun level(ms: Int?): String = when { ms == null -> "off"; ms <= 60 -> "good"; ms <= 120 -> "fair"; else -> "poor" }
    fun levelText(level: String): String = when (level) { "good" -> "流畅"; "fair" -> "一般"; "poor" -> "较差"; else -> "待测速" }
    fun serverOf(id: String?): DesktopServer? = servers.firstOrNull { it.id == id }
    fun identities(): List<DesktopIdentity> = snapshot.desktopIdentities()
    fun shownIdentity(): DesktopIdentity? = identities().firstOrNull { it.key == snapshot.account.displayIdentity?.id }
    fun srcOk(key: String): Boolean = when { key == "official" -> officialLoggedIn; key == "ts" -> tsLoggedIn
        else -> servers.any { "server:${it.id}" == key && it.loggedIn } }
    fun visibleDevices(): List<DesktopDevice> = devices.filter { it.id !in hiddenDevices }
    fun renameDevice(id: String, name: String) { unsupported("设备重命名") }
    fun removeDevice(id: String) { unsupported("设备删除") }
    fun hideDevice(id: String) { hiddenDevices += id; popover = null; view = DesktopView.All; showToast("已从当前列表隐藏设备") }
    fun device(id: String?): DesktopDevice? = devices.firstOrNull { it.id == id }
    fun hostOf(url: String): String = url.removePrefix("https://").removePrefix("http://").substringBefore("/")
    fun fpGroups(fp: String): List<String> = fp.filter { it.isDigit() || it.uppercaseChar() in 'A'..'F' }.uppercase().chunked(4)
    fun boundKeys(d: DesktopDevice): List<String> = d.via
    fun accountName(key: String): String = snapshot.orderedIdentities().firstOrNull { snapshot.sourceKey(it.id) == key }?.username.orEmpty()
    fun keyLabel(key: String): String = when (key) { "official" -> "官方服务器"; "ts" -> "Tailscale"; else -> "自有服务器" }
    fun keyLogin(key: String): DesktopModal = when (key) { "official" -> LoginOfficialModal(); "ts" -> LoginTsModal(); else -> AddServerModal() }
    fun reachable(d: DesktopDevice): List<DesktopLine> = lines().filter { it.ok && it.targetDeviceId == d.did && d.via.contains(it.srcKey) }
    fun fastest(d: DesktopDevice): DesktopLine? = reachable(d).firstOrNull()
    fun defaultPick(d: DesktopDevice): String? = reachable(d).firstOrNull { it.id == routeId }?.id ?: fastest(d)?.id
    fun hostHome(): String? = snapshot.hostProfile()?.let { p -> snapshot.account.profiles.firstOrNull { it.id == p.profileId }?.name }
    fun myFedServer(): DesktopServer? = null
    fun partnerPlan(p: PartnerInfo): String = "need-key"
    fun controllers(d: DesktopDevice): List<DesktopSession> = emptyList()
    fun isMineControlled(d: DesktopDevice): Boolean = snapshot.account.controls.values.any { p -> p.deviceId == d.did && p.sessions.any { it.state == "accepted" && it.target.deviceId == d.did && it.activeAt(snapshot.nowMillis / 1000) } }
    fun openDevice(id: String) { closeAllModals(); popover = null; view = DesktopView.Device(id); snapshot.savedDevice(id)?.let { perform(UiAction.Discover(it)) } }
    fun openModal(m: DesktopModal) {
        popover = null; modals += m
        if (m is ConnectRouteModal) snapshot.savedDevice(m.deviceId)?.let { perform(UiAction.Discover(it)) }
    }
    var guideReplay by mutableStateOf(0)
    fun replayGuides() { guideReplay++; closeAllModals(); popover = null; guideController.replay() }
    fun closeModal() { if (modals.lastOrNull() is ConnectModal) perform(UiAction.Stop); if (modals.isNotEmpty()) modals.removeAt(modals.lastIndex) }
    fun closeAllModals() { modals.clear() }
    fun openPopover(kind: DesktopPopoverKind, deviceId: String? = null) { popover = DesktopPopover(kind, deviceId) }
    fun showToast(msg: String) { toastMessage = msg; toastSeq++ }
    private fun unsupported(feature: String) { showToast("$feature 当前尚未接入") }
    fun fmtId(id: String): String = id
    fun pathOf(l: DesktopLine): PathInfo = PathInfo(l.name, keyLabel(l.src), l.src,
        listOf("查询真实线路", "等待伙伴批准", "媒体授权与画面准备", "首帧已呈现"), false, "")
    fun startConnect(target: ConnectTarget, line: DesktopLine?, mode: String, path: PathInfo? = null) {
        if (mode !in listOf("control", "view")) { unsupported("此连接模式"); return }
        val d = target.deviceId?.let { snapshot.savedDevice(it) }
        if (d == null || line == null) { unsupported("请查询并确认目标的真实线路"); return }
        val m = ConnectModal(target, line.id, mode, pathOf(line)); modals += m
        perform(UiAction.Connect(d, line.id, if (mode == "view") UiSessionMode.View else UiSessionMode.Control, true)) { if (it is UiResult.Unavailable) m.fail = true }
    }
    fun tickConnect(m: ConnectModal) { m.stage = snapshot.connectionStage(); m.fail = m.fail || snapshot.connectionFailure(); m.done = snapshot.streaming }
    fun addRecent(entry: RecentEntry) { /* 运行时收到真实首帧后记录。 */ }
    fun openSession(m: ConnectModal) { if (snapshot.liveClient) applySnapshot(snapshot) }
    fun sessionLines(): List<DesktopLine> = session?.deviceId?.let(::device)?.let(::reachable) ?: emptyList()
    fun sessionLatency(): Int? = snapshot.connection.latency?.takeIf { it.target == LatencyTarget.Device && !it.stale(snapshot.nowMillis) && it.reachable }?.milliseconds?.roundToInt()
    fun switchSessionLine(id: String) { perform(UiAction.SelectRoute(id)) }
    fun minimizeSession() { session = session?.copy(min = true); sessionOpen = false; popover = null }
    fun restoreSession() { session = session?.copy(min = false); sessionOpen = snapshot.liveClient; popover = null }
    fun endSession(msg: String = "已退出远控") { perform(UiAction.Stop) }
    fun logoutAll() { perform(UiAction.LogoutAll) }
    fun removeServer(id: String) { perform(UiAction.RemoveProfile(id)) }
    fun bitrateOf(pos: Float): Int { val m = 2.0 * 250.0.pow(pos / 100.0); val step = when { m < 50 -> 1; m < 200 -> 5; else -> 10 }; return (m / step).roundToInt().times(step).coerceIn(2, 500) }
    fun posOfBitrate(br: Int): Float = (100.0 * ln(br / 2.0) / ln(250.0)).toFloat().coerceIn(0f, 100f)
    fun sessionMbps(): String = "待实测"
    fun durationText(start: Long): String { val t = ((nowMillis - start).coerceAtLeast(0)) / 1000; return listOf(t / 3600, (t / 60) % 60, t % 60).joinToString(":") { it.toString().padStart(2, '0') } }
    fun reloadNow() { nowMillis = Clock.System.now().toEpochMilliseconds() }
}

data class PartnerInfo(val id: String, val home: String, val name: String, val natHard: Boolean = false, val server: String = "", val fp: String = "")
