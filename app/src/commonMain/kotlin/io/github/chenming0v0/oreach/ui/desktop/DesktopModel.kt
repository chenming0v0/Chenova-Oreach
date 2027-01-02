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
    val accepting: Boolean? = null,
    val memberKeys: Set<String> = setOf(id),
    val ownerAccount: String? = null,
    val ownerInstance: String? = null,
) {
    internal fun sameIdentity(other: DesktopDevice): Boolean = id == other.id && did == other.did &&
        profileId == other.profileId && ownerAccount == other.ownerAccount && ownerInstance == other.ownerInstance

    internal fun matchesTarget(target: SavedDevice): Boolean = id == target.trustKey && did == target.id &&
        profileId == target.profileId && ownerAccount == target.ownerAccount && ownerInstance == target.ownerInstance
}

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
    internal val originalDevice: SavedDevice? = null,
) : DesktopModal() {
    var stage by mutableStateOf(stage)
    var fail by mutableStateOf(fail)
    var done by mutableStateOf(done)
    internal var pathHint by mutableStateOf(pathHint)
    var failure by mutableStateOf<String?>(null)
}
class StreamSettingsModal(val device: SavedDevice) : DesktopModal()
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
class FavNewModal(id: String = "", code: String = "", name: String = "", err: String? = null,
    val editing: Boolean = false, val original: SavedDevice? = null) : DesktopModal() {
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
    var owner by mutableStateOf<AssistOwner?>(null)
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
    private var detailTarget: DesktopDevice? = null
    var view: DesktopView
        get() = currentView
        set(value) {
            initialViewResolved = true
            detailTarget = if (value is DesktopView.Device) visibleDevices().singleOrNull { it.id == value.id && !it.local } else null
            currentView = if (value is DesktopView.Device && detailTarget == null) DesktopView.All else value
        }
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
    val tsMachine get() = snapshot.tailscale.selfName?.let(::tailscaleDisplayName) ?: snapshot.account.localDevice?.name.orEmpty()
    val tsMachineRaw get() = snapshot.tailscale.selfName.orEmpty()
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
    internal var assistHost by mutableStateOf<AssistHostState?>(null)
        private set
    internal val favoriteCodes = FavoriteCodes()
    var partnerId by mutableStateOf("")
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
        snapshot.connection.info != null, via = snapshot.localSourceKeys(), did = snapshot.connection.info?.deviceId.orEmpty(), local = true)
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
            if (announce && (action !is UiAction.ConnectDevice || snapshot.remotePendingConnection == null && result is UiResult.Unavailable))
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
        if (snapshot.account.controls.mapValues { it.value.assistOwner() } !=
            value.account.controls.mapValues { it.value.assistOwner() } ||
            snapshot.account.identities.map { it.id to it.accountId }.toSet() !=
            value.account.identities.map { it.id to it.accountId }.toSet()) {
            favoriteCodes.clear()
            modals.filterIsInstance<FavNewModal>().filter { it.profileId != null }.forEach { dismiss(it) }
        }
        favoriteCodes.retain(value)
        snapshot = value
        modals.filterIsInstance<AssistModal>().filter { modal ->
            value.isOwnedDevice(SavedDevice(modal.id, "", modal.profileId)) || (modal.owner != null &&
                (value.account.controls[modal.profileId]?.assistOwner() != modal.owner ||
                    value.assistanceProfiles().none { it.id == modal.profileId }))
        }.forEach { dismiss(it) }
        assistHost = assistHost.reconcileHost(value) { action, done -> perform(action, onResult = done) }
        if (value.hostProtected) {
            popover = null
            // 收起旧配置弹窗时不触发连接弹窗的停止动作。
            modals.toList().forEach { dismiss(it) }
            modals.clear()
        }
        // 设备合并、切换账号或本机身份迟到时，旧详情不能改指新来源或残留选线。
        detailTarget?.let { previous ->
            if (visibleDevices().none { !it.local && it.sameIdentity(previous) }) {
                view = DesktopView.All
                popover = null
                modals.filter { modal ->
                    when (modal) {
                        is ConnectRouteModal -> modal.deviceId == previous.id
                        is ToolsModal -> modal.deviceId == previous.id
                        is AppsModal -> modal.deviceId == previous.id
                        is StreamSettingsModal -> previous.matchesTarget(modal.device)
                        is RenameModal -> modal.profileId == previous.profileId && modal.deviceId == previous.did
                        else -> false
                    }
                }.forEach { dismiss(it) }
            }
        }
        if (!initialViewResolved && value.account.loaded && !value.account.busy) {
            val visible = visibleDevices().filterNot { it.local }
            val first = visible.firstOrNull { it.canRequestControl } ?: visible.firstOrNull { it.online } ?: visible.firstOrNull()
            val engineInfo = value.connection.info
            val tailnetSettled = value.tailscale.initialized || value.tailscale.notice != null ||
                (engineInfo != null && engineInfo.capabilities["tailscale"] != true)
            val accountsSettled = value.account.storedProfileIds.all { it in value.account.servers }
            if (first != null) view = DesktopView.Device(first.id)
            else if (accountsSettled && tailnetSettled) view = DesktopView.All
        }
        modals.filterIsInstance<ConnectRouteModal>().filter { picker ->
            picker.visible && (picker.target ?: savedDevice(picker.deviceId))?.let(value::isLocalDevice) == true
        }.forEach { dismiss(it) }
        modals.filterIsInstance<ConnectModal>().filter { modal ->
            modal.visible && (modal.originalDevice ?: savedDevice(modal.target.deviceId))?.let(value::isLocalDevice) == true
        }.forEach { dismiss(it) }
        modals.filterIsInstance<ConnectRouteModal>().filter { it.visible && it.requested && !it.selectionInitialized }.forEach { picker ->
            if (!value.connection.routesBusy && value.connection.selectedDevice?.trustKey == picker.deviceId) {
                val candidate = device(picker.deviceId)?.let(::defaultPick)
                if (candidate != null) { picker.pick = candidate; picker.selectionInitialized = true }
            }
        }
        modals.filterIsInstance<ConnectModal>().forEach { tickConnect(it) }
        val auth = value.media.authorization
        if (value.liveClient && auth != null) {
            val old = session?.takeIf { it.sessionId == auth.sessionId }
            val route = line(auth.routeId)
            // 会话保留实际授权来源。切换列表主来源时只同步名称与状态。
            val key = auth.targetDevice().trustKey
            val name = devices.singleOrNull { key in it.memberKeys }?.name
                ?: value.connection.selectedDevice?.takeIf { it.trustKey == key }?.name ?: old?.name ?: auth.peerDeviceId
            session = DesktopSession(name, key,
                route?.let(::pathOf) ?: PathInfo(
                    value.connection.activeRouteName.orEmpty().let { if (auth.source == MediaAuthorizationSource.Tailscale) tailscaleDisplayName(it) else it },
                    "实际会话", "", emptyList(), false, ""
                ),
                auth.routeId, value.connection.activePath?.contains("relay", true) == true, old?.start ?: value.nowMillis,
                min = old?.min ?: false, volume = value.media.platform.volume, mode = value.mode, sessionId = auth.sessionId)
            // 授权时挂载媒体，进度弹窗留到真实首帧，避免首帧依赖挂载而死锁。
            if (old == null) sessionOpen = true
            if (value.streaming) modals.filterIsInstance<ConnectModal>().filter { it.done }.forEach { dismiss(it) }
        } else {
            session = value.remotePendingConnection?.let { pending ->
                val name = devices.singleOrNull { pending.device.trustKey in it.memberKeys }?.name
                    ?: if (pending.device.profileId == TAILSCALE_IDENTITY) tailscaleDisplayName(pending.device.name) else pending.device.name
                DesktopSession(name, pending.device.trustKey,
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
    fun visibleDevices(): List<DesktopDevice> = devices.filterNot { row -> row.local || row.memberKeys.any { it in hiddenDevices } }

    /** 搜索只筛展示行；即使命中别名，仍返回整行及其真实主键。 */
    internal fun searchDevices(query: String): List<DesktopDevice> {
        val rows = visibleDevices()
        val text = query.trim()
        if (text.isEmpty()) return rows
        fun matches(value: String) = value.contains(text, ignoreCase = true)
        val aliases = snapshot.projectDevices().filter {
            matches(it.device.name) || matches(it.device.id) || it.searchAliases.any(::matches)
        }.mapTo(mutableSetOf()) { it.key }
        return rows.filter { row ->
            matches(row.name) || matches(row.did) || row.memberKeys.any { it in aliases } ||
                row.via.any { matches(sourceLabel(it)) || matches(keyLabel(it)) }
        }
    }

    internal fun sourceLabel(key: String): String = when (key) {
        "official" -> "官方"
        "ts" -> "TS"
        "direct" -> "直连"
        else -> serverOf(key.removePrefix("server:"))?.name?.takeIf { it.isNotBlank() } ?: "自有"
    }
    fun renameDevice(profileId: String, id: String, name: String) {
        perform(UiAction.RenameDevice(profileId, id, name, userConfirmed = true))
    }
    fun removeDevice(id: String) { requestDeviceRevocation(id) }
    fun hideDevice(id: String) { hiddenDevices += id; popover = null; view = DesktopView.All; showToast("已从当前列表隐藏设备") }
    fun savedDevice(id: String?): SavedDevice? = id?.let { snapshot.savedDevice(it) }
        ?: snapshot.connection.selectedDevice?.takeIf { it.trustKey == id }
    fun device(id: String?): DesktopDevice? = devices.firstOrNull { it.id == id }
        ?: savedDevice(id)?.let(::desktopTarget)
    fun desktopTarget(device: SavedDevice) = DesktopDevice(
        device.trustKey,
        if (device.profileId == TAILSCALE_IDENTITY) tailscaleDisplayName(device.name) else device.name,
        "unknown", false,
        via = listOf(snapshot.sourceKey(device.profileId)), did = device.id, profileId = device.profileId,
        local = snapshot.isLocalDevice(device), ownerAccount = device.ownerAccount, ownerInstance = device.ownerInstance)
    fun hostOf(url: String): String = url.removePrefix("https://").removePrefix("http://").substringBefore("/")
    fun fpGroups(fp: String): List<String> = fp.filter { it.isDigit() || it.uppercaseChar() in 'A'..'F' }.uppercase().chunked(4)
    fun boundKeys(d: DesktopDevice): List<String> = d.via.distinct()
    fun accountName(key: String): String = snapshot.account.identities.firstOrNull { it.rememberedAt(snapshot.nowMillis / 1000) && snapshot.sourceKey(it.id) == key }?.username.orEmpty()
    fun keyLabel(key: String): String = when (key) { "official" -> "官方服务器"; "ts" -> "Tailscale"; else -> "自有服务器" }
    fun keyLogin(key: String): DesktopModal = when (key) { "official" -> LoginOfficialModal(); "ts" -> LoginTsModal(); else -> ServerDetailModal(key.removePrefix("server:")) }
    fun reachable(d: DesktopDevice): List<DesktopLine> = if (d.local || snapshot.connection.selectedDevice?.let(d::matchesTarget) != true) emptyList()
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
        val profile = snapshot.account.controls[auth.profileId] ?: return emptyList()
        if (!d.local || SavedDevice(profile.deviceId, "", profile.profileId).trustKey !in d.memberKeys) return emptyList()
        return profile.sessions.filter { it.id == auth.sessionId && it.target.deviceId == profile.deviceId &&
            it.state == "accepted" && it.activeAt(snapshot.nowMillis / 1000) }
    }
    fun isMineControlled(d: DesktopDevice): Boolean = !d.local && snapshot.streaming &&
        session?.deviceId?.let { it in d.memberKeys } == true

    internal fun controlTarget(expected: DesktopDevice): SavedDevice? {
        if (!expected.canRequestControl) return null
        val current = visibleDevices().singleOrNull { it.sameIdentity(expected) && it.canRequestControl } ?: return null
        return snapshot.savedDevice(current.id)?.takeIf {
            current.matchesTarget(it) && !snapshot.isLocalDevice(it) && actions?.state?.value?.canUseTarget(it) != false
        }
    }
    fun openDevice(id: String, expected: DesktopDevice? = null) {
        val shown = visibleDevices().singleOrNull { it.id == id && !it.local } ?: return
        if (expected != null && (expected.local || !shown.sameIdentity(expected))) return
        val device = snapshot.savedDevice(id) ?: return
        if (!shown.matchesTarget(device) || snapshot.isLocalDevice(device) || actions?.state?.value?.isLocalDevice(device) == true) return
        closeAllModals(); popover = null
        view = DesktopView.Device(id)
        if (shown.canRequestControl && !snapshot.media.retainsResources) perform(UiAction.Discover(device), announce = false)
    }
    fun openModal(m: DesktopModal) {
        if (m is ConnectRouteModal) {
            val current = actions?.state?.value ?: snapshot
            val device = m.target ?: savedDevice(m.deviceId) ?: return
            if (snapshot.isLocalDevice(device) || current.isLocalDevice(device)) return
        }
        popover = null
        modals.lastOrNull()?.onHide?.invoke()
        modals.removeAll { !it.visible }
        modals += m
        if (m is ConnectRouteModal && !m.guidePreview) discover(m)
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
        val current = actions?.state?.value ?: snapshot
        if (!m.visible || m.guidePreview || modals.lastOrNull() !== m) return
        val device = m.target ?: savedDevice(m.deviceId)
        if (device == null || device.trustKey != m.deviceId || snapshot.isLocalDevice(device) || !current.canUseTarget(device)) {
            m.error = "目标已变化或为本机，请重新选择其他设备。"
            return
        }
        m.pick = null; m.selectionInitialized = false; m.error = null; m.requested = true
        if (!reconnect && snapshot.connection.routesBusy && snapshot.connection.selectedDevice?.sameRecord(device) == true) return
        m.busy = true
        val action = if (reconnect) UiAction.PrepareReconnect(device, if (m.mode == "view") UiSessionMode.View else UiSessionMode.Control)
            else UiAction.Discover(device)
        m.operation = perform(action, false) { result -> m.busy = false; if (result is UiResult.Unavailable) m.error = result.reason }
    }
    /** 仅重试从设备页发起的快捷连接。手选线路仍需重新确认，临时协助不复用验证码。 */
    internal fun pendingRetry(pending: UiPendingConnection?): (() -> Unit)? {
        val runtime = actions ?: return null
        if (pending?.failure == null || !runtime.state.value.canRetry(pending)) return null
        return {
            // 失败页的旧回调不能停止新会话，哪怕前后两次目标相同。
            if (runtime.state.value.canRetry(pending)) {
                perform(UiAction.Stop, announce = false) { result ->
                    if (result is UiResult.Unavailable) showToast(result.reason)
                    // Stop 同步清除旧意图。ConnectDevice 等待停止及释放完成，再重新选线和校验。
                    else if (runtime.state.value.let { it.pendingConnection == null && it.canUseTarget(pending.device) }) {
                        perform(UiAction.ConnectDevice(pending.device, pending.mode))
                    }
                }
            }
        }
    }
    private fun UiSnapshot.canRetry(pending: UiPendingConnection): Boolean {
        if (remotePendingConnection !== pending || media.retainsResources || media.authorization != null ||
            connection.busy || connection.phase !in listOf(LinkPhase.Failed, LinkPhase.Idle) ||
            connection.identityConflict != null || connection.selectedDevice?.sameRecord(pending.device) != true) return false
        when (pending.failureCode) {
            "timeout", "io", "unavailable", "transport_closed", "network_not_initialized", "device_offline",
            "tailnet_service_unreachable", "tailnet_service_timeout", "route_expired", "route_unavailable", "session_expired", "authorization_expired" -> Unit
            else -> return false
        }
        val device = pending.device
        if (device.assistId != null || device.profileId == null ||
            (device.profileId != TAILSCALE_IDENTITY && (device.ownerAccount == null || device.ownerInstance == null))) return false
        return canUseTarget(device)
    }
    private fun UiSnapshot.canUseTarget(device: SavedDevice): Boolean {
        if (isLocalDevice(device)) return false
        val row = desktopDevices().singleOrNull { device.trustKey in it.memberKeys }
        if (row != null) return row.matchesTarget(device) && row.canRequestControl
        // 无账号归属的手动选线只能沿用当前选中的原始记录。
        return device.profileId != TAILSCALE_IDENTITY && device.ownerAccount == null && device.ownerInstance == null &&
            connection.selectedDevice?.sameRecord(device) == true
    }
    fun reconnect(m: ConnectModal) {
        val id = m.target.deviceId ?: return
        if (!m.visible || modals.lastOrNull() !== m) return
        val device = savedDevice(id)
        if (device == null || m.originalDevice?.sameRecord(device) == false || !snapshot.canUseTarget(device) ||
            actions?.state?.value?.canUseTarget(device) == false) {
            m.failure = "设备或账号已变化，请返回设备列表重新选择"
            return
        }
        dismiss(m)
        val picker = ConnectRouteModal(id, m.mode, null, device)
        modals += picker
        discover(picker, reconnect = true)
    }
    fun toggleFavorite(key: String) {
        snapshot.savedDevice(key)?.takeUnless { snapshot.isOwnedDevice(it) }?.let { perform(UiAction.ToggleFavorite(it)) }
    }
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
        if (desktop == null || !snapshot.canUseTarget(d) || actions?.state?.value?.canUseTarget(d) == false ||
            !snapshot.desktopCanConnect(d, line.id) || reachable(desktop).none { it.id == line.id }) {
            showToast("所选设备或线路已失效，请刷新并确认")
            return
        }
        modals.filterIsInstance<ConnectRouteModal>().forEach { dismiss(it) }
        val m = ConnectModal(
            target, line.id, mode, pathOf(line),
            pathHint = snapshot.connection.selectedConnectionPathHint(line.id), originalDevice = d,
        )
        modals += m
        m.operation = perform(UiAction.Connect(d, line.id, if (mode == "view") UiSessionMode.View else UiSessionMode.Control, true),
            announce = false) {
            if (it is UiResult.Unavailable) { m.fail = true; m.failure = it.deviceConnectionFailure() }
            else {
                // 新弹窗可能先收到旧快照；本次动作完成时重新读取失败及其文案。
                m.fail = snapshot.connectionFailure()
                m.failure = snapshot.deviceConnectionFailure()
            }
        }
    }
    fun tickConnect(m: ConnectModal) {
        val stage = snapshot.connectionStage()
        m.stage = if (snapshot.connectionFailure()) maxOf(m.stage, stage) else stage
        m.failure = snapshot.deviceConnectionFailure() ?: m.failure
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
