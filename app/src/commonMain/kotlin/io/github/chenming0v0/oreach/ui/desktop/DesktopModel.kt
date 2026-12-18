// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.chenming0v0.oreach.ui.guide.GuideController
import io.github.chenming0v0.oreach.ui.guide.GuideRegistry
import io.github.chenming0v0.oreach.ui.guide.GuideSeenStore
import io.github.chenming0v0.oreach.ui.guide.InMemoryGuideSeenStore
import io.github.chenming0v0.oreach.ui.guide.GuideScreen
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset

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
    val via: List<String>,
    val did: String,
    val seen: String? = null,
    val profileId: String? = null,
    val local: Boolean = false, val assistanceUnknown: Boolean = false,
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

sealed class DesktopModal {
    var visible by mutableStateOf(true)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var onHide: (() -> Unit)? = null
    var operation: Job? = null
}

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
class RegistrationAccountModal(val profileId: String) : DesktopModal() {
    val draft = RegistrationDraft()
    var modeRequested by mutableStateOf(false)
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
    var username by mutableStateOf("")
    var certificate by mutableStateOf("")
    var trusted by mutableStateOf(false)
    var savedProfileId by mutableStateOf<String?>(null)
    var err by mutableStateOf(err)
}
class ServerDetailModal(val serverId: String) : DesktopModal() {
    var username by mutableStateOf("")
    var password by mutableStateOf("")
    var removing by mutableStateOf(false)
}
class AccountModal : DesktopModal()
class RouteModal(measuring: Boolean = false) : DesktopModal() {
    var measuring by mutableStateOf(measuring)
}
class DisplayModal : DesktopModal()
class ConnectRouteModal(
    val deviceId: String,
    val mode: String,
    pick: String?,
    val target: SavedDevice? = null,
    val guidePreview: Boolean = false,
) : DesktopModal() {
    var pick by mutableStateOf(pick)
    var requested by mutableStateOf(false)
    var selectionInitialized by mutableStateOf(false)
}
class ConnectModal(
    val target: ConnectTarget,
    val lineId: String?,
    val mode: String,
    val path: PathInfo,
    stage: Int = 0,
    fail: Boolean = false,
    done: Boolean = false,
    pathHint: String? = null,
) : DesktopModal() {
    var stage by mutableStateOf(stage)
    var fail by mutableStateOf(fail)
    var done by mutableStateOf(done)
    internal var pathHint by mutableStateOf(pathHint)
    var failure by mutableStateOf<String?>(null)
}
class DeviceInfoModal(val deviceId: String) : DesktopModal()
class RevokeDeviceModal(val target: UiDeviceRevocation) : DesktopModal()
class RenameModal(val profileId: String?, val deviceId: String, value: String) : DesktopModal() {
    var value by mutableStateOf(value)
}
class ToolsModal(val deviceId: String) : DesktopModal()
class AppsModal(val deviceId: String, selected: Set<String> = emptySet()) : DesktopModal() {
    var selected by mutableStateOf(selected)
}
class HowAddModal : DesktopModal()
class FavNewModal(id: String = "", code: String = "", name: String = "", err: String? = null, val editing: Boolean = false) : DesktopModal() {
    var id by mutableStateOf(id)
    var code by mutableStateOf(code)
    var profileId by mutableStateOf<String?>(null)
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
    var profileId by mutableStateOf<String?>(null)
    var stage by mutableStateOf(stage)
    var code by mutableStateOf(code)
    var url by mutableStateOf(url)
    var key by mutableStateOf(key)
    var pick by mutableStateOf(pick)
    var err by mutableStateOf(err)
}

enum class DesktopPopoverKind { Screen, Notice, Account, Menu, DeviceMenu, ControlCenter }

data class DesktopPopover(val kind: DesktopPopoverKind, val deviceId: String? = null)
data class DesktopAnchorKey(val kind: DesktopPopoverKind, val deviceId: String? = null)

sealed class DesktopView {
    data class Device(val id: String) : DesktopView()
    data object All : DesktopView()
    data object Assist : DesktopView()
    data object Favorites : DesktopView()
    data object Servers : DesktopView()
    data object Settings : DesktopView()
}

class DesktopModel(private val scope: CoroutineScope? = null, val actions: UiActions? = null, preview: UiSnapshot? = null,
    guideSeenStore: GuideSeenStore = InMemoryGuideSeenStore(),
    systemSettingsPort: DesktopSystemSettingsPort = DesktopSystemSettingsPort.Unavailable) {
    val systemSettings = DesktopSystemSettingsState(scope, systemSettingsPort)
    var snapshot by mutableStateOf(preview?.also { require(it.preview) } ?: UiSnapshot())
        private set
    var systemDark by mutableStateOf(true)
    var dark: Boolean
        get() = when (snapshot.theme) { ThemeMode.Dark -> true; ThemeMode.Light -> false; ThemeMode.System -> systemDark }
        set(value) { perform(UiAction.SetTheme(if (value) ThemeMode.Dark else ThemeMode.Light)) }
    private var currentView by mutableStateOf<DesktopView>(DesktopView.All)
    private var initialViewResolved = false
    var view: DesktopView
        get() = currentView
        set(value) { initialViewResolved = true; currentView = value }
    var officialLoggedIn: Boolean
        get() = snapshot.account.officialIdentity != null || snapshot.account.officialStored
        set(value) { if (!value) snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }?.let { perform(UiAction.Logout(it.id)) }
            else unsupported("请使用账号登录动作") }
    var officialAccount: String
        get() = snapshot.account.officialIdentity?.username.orEmpty()
        set(value) { }
    var tsLoggedIn: Boolean
        get() = snapshot.tailscale.loggedIn
        set(value) { if (!value) perform(UiAction.LogoutTailscale) else unsupported("请使用 Tailscale 授权动作") }
    val tsName get() = snapshot.tailscale.displayName
    val tsTailnet get() = if (snapshot.tailscale.reconnecting) "正在重连" else snapshot.tailscale.backendState
    val tsMachine get() = snapshot.tailscale.selfName ?: snapshot.account.localDevice?.name.orEmpty()
    val servers: List<DesktopServer> get() = snapshot.desktopServers()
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
    internal val refreshPolicy = AssistRefreshPolicy()
    internal val favoriteCodes = FavoriteCodes()
    internal var invitation by mutableStateOf<AssistCode?>(null)
    internal var issuingInvitation by mutableStateOf(false)
    var partnerId by mutableStateOf("")
    var assistProfileId by mutableStateOf<String?>(null)
    private var hostShown by mutableStateOf(false)
    var host: DesktopHost
        get() = snapshot.hostProfile().let { profile -> DesktopHost(
            allow = profile?.listeningAt(snapshot.nowMillis / 1000) == true, id = profile?.deviceId.orEmpty(), show = hostShown) }
        set(value) {
            hostShown = value.show
        }
    val recent: List<RecentEntry> get() = snapshot.recentDevices().map {
        RecentEntry(it.name, deviceId = it.trustKey, path = snapshot.sourceKey(it.profileId), whenText = it.lastConnectedAt?.let(snapshot::recentTime).orEmpty())
    }
    val favorites: List<FavoriteEntry> get() = snapshot.partnerFavorites().map { FavoriteEntry(it.name, it.trustKey) }
    var settingsTab by mutableStateOf("general")
    var prefs: DesktopPrefs
        get() = DesktopPrefs(autostart = systemSettings.autoStart.value.enabled == true,
            nosleep = systemSettings.preventSleep.value.enabled == true, autoMeasure = false, autoRelay = false, lockAfter = false)
        set(value) {
            val current = prefs
            if (value.autostart != current.autostart) systemSettings.set(DesktopSystemSetting.AutoStart, value.autostart)
            if (value.nosleep != current.nosleep) systemSettings.set(DesktopSystemSetting.PreventSleep, value.nosleep)
            if (value.copy(autostart = current.autostart, nosleep = current.nosleep) != current) unsupported("此平台设置")
        }
    val apps = mutableStateMapOf<String, List<String>>()
    val hiddenDevices = mutableStateListOf<String>()
    val modals = mutableStateListOf<DesktopModal>()
    var popover by mutableStateOf<DesktopPopover?>(null)
    val anchors = mutableStateMapOf<DesktopAnchorKey, Rect>()
    var surfaceOrigin by mutableStateOf(Offset.Zero)
    var session by mutableStateOf<DesktopSession?>(null)
    var sessionOpen by mutableStateOf(false)
    var ctlOpen by mutableStateOf(false)
    val guideTargets = GuideTargets()
    val guideRegistry = GuideRegistry(guideSeenStore)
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
    val devices: List<DesktopDevice> get() = snapshot.desktopDevices()
    val local get() = DesktopDevice("local", snapshot.account.localDevice?.name ?: "本机", "win",
        snapshot.connection.info != null, via = emptyList(), did = snapshot.connection.info?.deviceId.orEmpty(), local = true)
    val localName get() = local.name
    val officialLineDefs get() = lines().filter { it.src == "official" }.map { Triple(it.id, it.name, it.base) }
    val tsLineDefs get() = lines().filter { it.src == "ts" }.map { Triple(it.id, it.name, it.base) }

    fun perform(action: UiAction, announce: Boolean = true, onResult: (UiResult) -> Unit = {}): Job? {
        val activeScope = scope
        if (activeScope == null || actions == null) {
            val result = UiResult.Unavailable("当前页面未连接运行时")
            if (announce) showToast(result.reason)
            onResult(result)
            return null
        }
        val immediate = action is UiAction.ConnectDevice || action == UiAction.Stop
        val job = activeScope.launch(start = if (immediate) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
            val result = try { actions.dispatch(action) }
                catch (_: TimeoutCancellationException) { UiResult.Unavailable("操作等待超时，请检查状态后重试") }
            applySnapshot(actions.state.value)
            if (announce && (action !is UiAction.ConnectDevice || snapshot.pendingConnection == null && result is UiResult.Unavailable))
                showToast(result.message())
            onResult(result)
        }
        if (immediate) applySnapshot(actions.state.value)
        return job
    }
    fun submit(m: DesktopModal, action: UiAction, completed: () -> Unit = {}) {
        if (m.busy || !m.visible) return
        m.busy = true; m.error = null
        perform(action, announce = false) { result ->
            m.busy = false
            if (!m.visible || m !in modals) return@perform
            when (result) {
                is UiResult.Unavailable -> m.error = result.reason
                is UiResult.Completed -> completed()
                is UiResult.Accepted -> Unit
            }
        }
    }
    internal val routeHistory = RouteLatencyHistory()
    fun applySnapshot(value: UiSnapshot) {
        routeHistory.record(value)
        if (value.hostProfile()?.accountId != snapshot.hostProfile()?.accountId ||
            value.hostProfile()?.profileId != snapshot.hostProfile()?.profileId) invitation = null
        if (snapshot.account.identities.map { it.id to it.accountId }.toSet() !=
            value.account.identities.map { it.id to it.accountId }.toSet()) favoriteCodes.clear()
        favoriteCodes.retain(value)
        snapshot = value
        if (refreshPolicy.ended(value) && !issuingInvitation) {
            val previous = invitation
            val profile = value.hostProfile()
            invitation = null
            if (refreshPolicy.automatic && previous != null && profile != null) {
                issuingInvitation = true
                perform(UiAction.IssueAssistCode(profile.profileId, custom = previous.custom, customOnly = previous.customOnly)) { result ->
                    issuingInvitation = false
                    if (snapshot.hostProfile()?.accountId == profile.accountId && snapshot.hostProfile()?.profileId == profile.profileId) {
                        invitation = (result as? UiResult.Completed)?.assistCode
                    }
                }
            }
        }
        if (value.hostProtected) {
            popover = null
            // 收起旧配置弹窗时不触发连接弹窗的停止动作。
            modals.toList().forEach { dismiss(it) }
            modals.clear()
        }
        if (!initialViewResolved && value.account.loaded && !value.account.busy) {
            val visible = visibleDevices().filterNot { it.local }
            val first = visible.firstOrNull { it.online } ?: visible.firstOrNull()
            val engineInfo = value.connection.info
            val tailnetSettled = value.tailscale.initialized || value.tailscale.notice != null ||
                (engineInfo != null && engineInfo.capabilities["tailscale"] != true)
            val accountsSettled = value.account.storedProfileIds.all { it in value.account.servers }
            if (first != null) view = DesktopView.Device(first.id)
            else if (accountsSettled && tailnetSettled) view = DesktopView.All
        }
        modals.filterIsInstance<ConnectRouteModal>().filter { it.visible && it.requested && !it.selectionInitialized }.forEach { picker ->
            if (!value.connection.routesBusy && value.connection.selectedDevice?.trustKey == picker.deviceId) {
                val candidate = device(picker.deviceId)?.let(::defaultPick)
                if (candidate != null) { picker.pick = candidate; picker.selectionInitialized = true }
            }
        }
        modals.filterIsInstance<ConnectModal>().forEach { tickConnect(it) }
        val auth = value.media.authorization
        if (value.liveClient && auth != null) {
            val target = value.projectDevices().firstOrNull { it.device.id == auth.peerDeviceId &&
                it.device.profileId == (if (auth.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else auth.profileId) }
            val old = session?.takeIf { it.sessionId == auth.sessionId }
            val route = line(auth.routeId)
            val actualTarget = target?.device ?: value.connection.selectedDevice?.takeIf {
                it.id == auth.peerDeviceId && it.profileId == (if (auth.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else auth.profileId)
            } ?: SavedDevice(auth.peerDeviceId, auth.peerDeviceId, if (auth.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else auth.profileId)
            session = DesktopSession(actualTarget.name, actualTarget.trustKey,
                route?.let(::pathOf) ?: PathInfo(value.connection.activeRouteName.orEmpty(), "实际会话", "", emptyList(), false, ""),
                auth.routeId, value.connection.activePath?.contains("relay", true) == true, old?.start ?: value.nowMillis,
                min = old?.min ?: false, volume = value.media.platform.volume, mode = value.mode, sessionId = auth.sessionId)
            // 授权时挂载媒体，进度弹窗留到真实首帧，避免首帧依赖挂载而死锁。
            if (old == null) sessionOpen = true
            if (value.streaming) modals.filterIsInstance<ConnectModal>().filter { it.done }.forEach { dismiss(it) }
        } else {
            session = value.pendingConnection?.let { pending ->
                DesktopSession(pending.device.name, pending.device.trustKey,
                    PathInfo("正在连接", "等待实际路径", "", emptyList(), false, ""), null, false,
                    pending.startedAt, mode = pending.mode)
            }
            sessionOpen = session != null
        }
    }
    fun toggleSide(key: String) { collapsedSide[key] = !(collapsedSide[key] ?: false) }
    fun toggleGroup(key: String) { collapsedGroups[key] = !(collapsedGroups[key] ?: false) }
    fun isGroupCollapsed(key: String) = collapsedGroups[key] == true
    fun lines(): List<DesktopLine> = snapshot.desktopLines()
    fun line(id: String?): DesktopLine? = lines().firstOrNull { it.id == id }
    fun autoLine(filter: ((DesktopLine) -> Boolean)? = null): DesktopLine? = lines().filter { it.ok && (filter == null || filter(it)) }.let { available ->
        val best = snapshot.fastestCandidate(available.map(DesktopLine::id))
        available.firstOrNull { it.id == best } ?: available.firstOrNull()
    }
    fun isAuto() = snapshot.connection.routes.selectedId == null
    fun currentLine(): DesktopLine? = if (isAuto()) autoLine() else line(routeId)?.takeIf { it.ok }
    fun lineMeta(l: DesktopLine): String = snapshot.routeSummaryFor(l.id, l.srcKey)
    fun latOf(l: DesktopLine?): Int? = l?.base
    fun level(ms: Int?): String = when { ms == null -> "off"; ms <= 60 -> "good"; ms <= 120 -> "fair"; else -> "poor" }
    fun levelText(level: String): String = when (level) { "good" -> "流畅"; "fair" -> "一般"; "poor" -> "较差"; else -> "待测速" }
    fun serverOf(id: String?): DesktopServer? = servers.firstOrNull { it.id == id }
    fun identities(): List<DesktopIdentity> = snapshot.desktopIdentities()
    fun shownIdentity(): DesktopIdentity? = identities().let { identities ->
        identities.firstOrNull { it.key == snapshot.account.pinnedIdentityId } ?: identities.firstOrNull()
    }
    fun srcOk(key: String): Boolean = when { key == "official" -> officialLoggedIn; key == "ts" -> tsLoggedIn
        else -> servers.any { "server:${it.id}" == key && it.loggedIn } }
    fun visibleDevices(): List<DesktopDevice> = devices.filter { it.id !in hiddenDevices }
    fun renameDevice(profileId: String, id: String, name: String) {
        perform(UiAction.RenameDevice(profileId, id, name, userConfirmed = true))
    }
    fun removeDevice(id: String) { requestDeviceRevocation(id) }
    fun hideDevice(id: String) { hiddenDevices += id; popover = null; view = DesktopView.All; showToast("已从当前列表隐藏设备") }
    fun savedDevice(id: String?): SavedDevice? = id?.let { snapshot.savedDevice(it) }
        ?: snapshot.connection.selectedDevice?.takeIf { it.trustKey == id }
    fun device(id: String?): DesktopDevice? = devices.firstOrNull { it.id == id }
        ?: savedDevice(id)?.let(::desktopTarget)
    fun desktopTarget(device: SavedDevice) = DesktopDevice(device.trustKey, device.name, "unknown", false,
        via = listOf(snapshot.sourceKey(device.profileId)), did = device.id, profileId = device.profileId)
    fun hostOf(url: String): String = url.removePrefix("https://").removePrefix("http://").substringBefore("/")
    fun fpGroups(fp: String): List<String> = fp.filter { it.isDigit() || it.uppercaseChar() in 'A'..'F' }.uppercase().chunked(4)
    fun boundKeys(d: DesktopDevice): List<String> = d.via
    fun accountName(key: String): String = snapshot.account.identities.firstOrNull { it.rememberedAt(snapshot.nowMillis / 1000) && snapshot.sourceKey(it.id) == key }?.username.orEmpty()
    fun keyLabel(key: String): String = when (key) { "official" -> "官方服务器"; "ts" -> "Tailscale"; else -> "自有服务器" }
    fun keyLogin(key: String): DesktopModal = when (key) { "official" -> LoginOfficialModal(); "ts" -> LoginTsModal(); else -> ServerDetailModal(key.removePrefix("server:")) }
    fun reachable(d: DesktopDevice): List<DesktopLine> = if (snapshot.connection.selectedDevice?.trustKey != d.id) emptyList()
        else lines().filter { it.ok && it.targetDeviceId == d.did && d.via.contains(it.srcKey) &&
            (if (it.src == "ts") d.profileId == TAILSCALE_IDENTITY else it.serverId == d.profileId) }
    fun fastest(d: DesktopDevice): DesktopLine? = reachable(d).let { choices ->
        val fastest = snapshot.fastestCandidate(choices.map { it.id })
        choices.firstOrNull { it.id == fastest } ?: choices.firstOrNull()
    }
    fun defaultPick(d: DesktopDevice): String? = reachable(d).firstOrNull { it.id == routeId }?.id ?: fastest(d)?.id
    fun hostHome(): String? = snapshot.hostProfile()?.let { p -> snapshot.account.profiles.firstOrNull { it.id == p.profileId }?.name }
    fun controllers(d: DesktopDevice): List<ControlSession> {
        val auth = snapshot.media.authorization?.takeIf { it.role == MediaRole.Host && snapshot.media.retainsResources } ?: return emptyList()
        val profile = snapshot.account.controls[d.profileId] ?: return emptyList()
        if (d.did != profile.deviceId || auth.profileId != profile.profileId) return emptyList()
        return profile.sessions.filter { it.id == auth.sessionId && it.target.deviceId == profile.deviceId &&
            it.state == "accepted" && it.activeAt(snapshot.nowMillis / 1000) }
    }
    fun isMineControlled(d: DesktopDevice): Boolean = snapshot.streaming && session?.deviceId == d.id
    fun openDevice(id: String) {
        if (device(id)?.local == true) return
        val device = savedDevice(id) ?: return
        closeAllModals(); popover = null
        val shown = visibleDevices().firstOrNull { it.id == id }
        if (shown != null) {
            view = DesktopView.Device(id)
            if (!shown.local && shown.online && !snapshot.media.retainsResources) perform(UiAction.Discover(device), announce = false)
        } else openModal(ConnectRouteModal(id, "control", null, device))
    }
    fun openModal(m: DesktopModal) {
        popover = null
        modals.lastOrNull()?.onHide?.invoke()
        modals.removeAll { !it.visible }
        modals += m
        if (m is ConnectRouteModal) discover(m)
    }
    var guideReplay by mutableStateOf(0)
    fun replayGuides() { guideReplay++; closeAllModals(); popover = null; guideController.replay() }
    fun dismiss(m: DesktopModal, stop: Boolean = false) {
        if (!m.visible) return
        m.visible = false
        m.operation?.cancel(); m.operation = null
        m.onHide?.invoke(); m.onHide = null
        when (m) {
            is LoginOfficialModal -> m.password = ""
            is RegistrationAccountModal -> m.draft.clearSecrets()
            is LoginTsModal -> m.key = ""
            is AddServerModal -> m.pwd = ""
            is ServerDetailModal -> m.password = ""
            is FavNewModal -> m.code = ""
            is AssistModal -> { m.code = ""; m.key = "" }

            else -> Unit
        }
        if (stop) when (m) {
            is ConnectModal -> perform(UiAction.Stop)
            is ConnectRouteModal -> if (m.requested) perform(UiAction.CancelDiscovery(m.deviceId), announce = false)
            else -> Unit
        }
    }
    fun closeModal() { modals.lastOrNull()?.let { dismiss(it, stop = true) } }
    fun finishModal(m: DesktopModal) { if (!m.visible) modals.remove(m); modals.removeAll { !it.visible } }
    fun closeAllModals() { modals.toList().forEach { dismiss(it, stop = true) } }
    fun completeRegistration(m: RegistrationAccountModal) {
        if (!m.visible) return
        val parent = modals.getOrNull(modals.indexOf(m) - 1)
        when (parent) {
            is LoginOfficialModal -> { parent.account = m.draft.username.trim(); parent.password = "" }
            is ServerDetailModal -> { parent.username = m.draft.username.trim(); parent.password = "" }
            is AddServerModal -> { parent.username = m.draft.username.trim(); parent.pwd = "" }
            else -> Unit
        }
        dismiss(m)
        showToast("账号已创建，请登录")
    }
    fun completeLogin(m: DesktopModal) {
        dismiss(m)
        modals.filterIsInstance<LoginPickModal>().forEach { dismiss(it) }
    }
    fun openPopover(kind: DesktopPopoverKind, deviceId: String? = null) { popover = DesktopPopover(kind, deviceId) }
    fun discover(m: ConnectRouteModal, reconnect: Boolean = false) {
        val device = m.target ?: savedDevice(m.deviceId)
        if (device == null) { m.error = "设备已移除，请重新选择"; return }
        m.pick = null; m.selectionInitialized = false; m.error = null; m.requested = true
        if (!reconnect && snapshot.connection.routesBusy && snapshot.connection.selectedDevice?.trustKey == device.trustKey) return
        m.busy = true
        val action = if (reconnect) UiAction.PrepareReconnect(device, if (m.mode == "view") UiSessionMode.View else UiSessionMode.Control)
            else UiAction.Discover(device)
        m.operation = perform(action, false) { result -> m.busy = false; if (result is UiResult.Unavailable) m.error = result.reason }
    }
    fun reconnect(m: ConnectModal) {
        val id = m.target.deviceId ?: return
        dismiss(m)
        val picker = ConnectRouteModal(id, m.mode, null, savedDevice(id))
        modals += picker
        discover(picker, reconnect = true)
    }
    fun toggleFavorite(key: String) { savedDevice(key)?.let { perform(UiAction.ToggleFavorite(it)) } }
    fun showToast(msg: String) { toastMessage = msg; toastSeq++ }
    fun unsupported(feature: String) { perform(UiAction.Unsupported(feature)) }
    fun fmtId(id: String): String = id
    fun pathOf(l: DesktopLine): PathInfo = PathInfo(l.name, keyLabel(l.src), l.src,
        listOf("查询线路", "建立加密连接", "准备远程画面", "画面已连接"), false, "")
    fun startConnect(target: ConnectTarget, line: DesktopLine?, mode: String, path: PathInfo? = null) {
        if (modals.any { it is ConnectModal && it.visible }) return
        if (mode !in listOf("control", "view")) { unsupported("此连接模式"); return }
        val d = savedDevice(target.deviceId)
        if (d == null || line == null) { unsupported("请查询并确认目标的真实线路"); return }
        val desktop = device(d.trustKey)
        if (desktop == null || reachable(desktop).none { it.id == line.id }) { unsupported("所选线路已失效，请刷新并确认"); return }
        modals.filterIsInstance<ConnectRouteModal>().forEach { dismiss(it) }
        val m = ConnectModal(
            target, line.id, mode, pathOf(line),
            pathHint = snapshot.connection.selectedConnectionPathHint(line.id),
        )
        modals += m
        m.operation = perform(UiAction.Connect(d, line.id, if (mode == "view") UiSessionMode.View else UiSessionMode.Control, true)) {
            if (it is UiResult.Unavailable) { m.fail = true; m.failure = it.reason }
            else {
                // 新弹窗可能先收到旧快照；本次动作完成时重新读取失败及其文案。
                m.fail = snapshot.connectionFailure()
                m.failure = snapshot.media.notice?.message ?: snapshot.connection.notice?.message
            }
        }
    }
    fun tickConnect(m: ConnectModal) {
        val stage = snapshot.connectionStage()
        m.stage = if (snapshot.connectionFailure()) maxOf(m.stage, stage) else stage
        m.failure = snapshot.media.notice?.message ?: snapshot.connection.notice?.message ?: m.failure
        m.fail = m.fail || snapshot.connectionFailure()
        snapshot.connection.confirmedConnectionPathHint(m.lineId)?.let { m.pathHint = it }
        val auth = snapshot.media.authorization
        m.done = snapshot.streaming && auth?.routeId == m.lineId && sessionTargetMatches(snapshot, m.target.deviceId)
    }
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
