// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*

enum class PhoneTab(val label: String, val icon: String) {
    Devices("我的设备", "devices"),
    Assist("远程协助", "assist"),
    Servers("服务器", "server"),
    Mine("我的", "me"),
}

enum class SourceKind(val label: String, val short: String, val icon: String) {
    Official("官方服务器", "官方", "srv"),
    Server("自有服务器", "自有", "srv"),
    Tailscale("Tailscale", "TS", "srv"),
    None("", "", "srv"),
}

enum class DeviceOs { Windows, Android }

enum class DeviceMode(val label: String, val last: String) {
    Control("远程控制", "进入远控画面"),
    Files("文件传输", "打开文件传输"),
    View("观看模式", "进入观看模式"),
    Term("终端", "打开终端"),
}

enum class PartnerHome { Official, Fed, Private }

data class PhoneDevice(
    val id: String,
    val name: String,
    val os: DeviceOs,
    val online: Boolean,
    val shot: Boolean = false,
    val via: List<String>,
    val did: String,
    val seen: String? = null,
    val natHard: Boolean = false,
    val profileId: String? = null,
    val platform: String = "unknown",
    val local: Boolean = false, val assistanceUnknown: Boolean = false,
)

data class PhoneServer(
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

data class PhoneLine(
    val id: String,
    val name: String,
    val sub: String,
    val base: Int?,
    val src: SourceKind,
    val srcKey: String,
    val ok: Boolean,
    val offline: Boolean = false,
    val server: PhoneServer? = null,
    val latencyLabel: String = "待测速",
    val targetDeviceId: String? = null,
)

data class PhoneIdentity(
    val key: String,
    val kind: SourceKind,
    val label: String,
    val name: String,
    val extra: String? = null,
)

data class PhonePartner(
    val id: String,
    val label: String,
    val home: PartnerHome,
    val name: String,
    val natHard: Boolean = false,
    val server: String? = null,
    val fp: String? = null,
)

data class RecentEntry(
    val name: String,
    val deviceId: String? = null,
    val partnerId: String? = null,
    val path: String,
    val whenText: String,
)

data class FavoriteEntry(val name: String, val id: String)

data class ConnectPath(
    val name: String,
    val label: String,
    val src: SourceKind,
    val stages: List<String>,
    val relayable: Boolean,
    val relayText: String,
)

data class PhoneSession(
    val name: String,
    val deviceId: String?,
    val pathName: String,
    val lineId: String?,
    val relay: Boolean,
    val mode: DeviceMode = DeviceMode.Control,
    val sessionId: String? = null,
)

data class ToastMessage(val id: Int, val text: String)

/** 平台返回键接到界面上的回调；返回 true 表示界面已经消费。 */
class PhoneBackController {
    var handler: (() -> Boolean)? = null
    internal var sessionHandler: (() -> Boolean)? = null
}

class HostState(private val profile: () -> ControlProfile? = { null }, private val now: () -> Long = { 0 }) {
    val allow: Boolean get() = profile()?.listeningAt(now() / 1000) == true
    val id: String get() = profile()?.deviceId.orEmpty()
    val code: String get() = ""
    var show by mutableStateOf(false)
}

sealed class PhoneModal {
    var closing by mutableStateOf(false)
    var pending by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    class LoginServer(val profileId: String) : PhoneModal() {
        var account by mutableStateOf("")
        var password by mutableStateOf("")
    }
    class RegisterAccount(val profileId: String) : PhoneModal() {
        val draft = RegistrationDraft()
        var modeRequested by mutableStateOf(false)
    }
    class LoginPick : PhoneModal()
    class LoginOfficial : PhoneModal() {
        var account by mutableStateOf("")
        var password by mutableStateOf("")
    }

    class OfficialDetail : PhoneModal()
    class LoginTs : PhoneModal() {
        var waiting by mutableStateOf(false)
        var keyMode by mutableStateOf(false)
        var key by mutableStateOf("")
    }

    class TsDetail : PhoneModal()
    class AddServer : PhoneModal() {
        var existingProfileId: String? = null
        var savedProfileId by mutableStateOf<String?>(null)
        var certificate by mutableStateOf("")
        var username by mutableStateOf("")
        var step by mutableStateOf(1)
        var url by mutableStateOf("")
        var fp by mutableStateOf("")
        var name by mutableStateOf("")
        var pwd by mutableStateOf("")
    }

    class ServerDetail(val id: String) : PhoneModal()
    class Account : PhoneModal()
    class DisplayPick : PhoneModal()
    class FilterPick : PhoneModal()
    class RoutePick : PhoneModal() {
        var measuring by mutableStateOf(false)
    }
    class ConnectRoute(val deviceId: String, val mode: DeviceMode, initialPick: String?) : PhoneModal() {
        var pick by mutableStateOf(initialPick)
        internal var refreshedExpiredRouteId: String? = null
        internal var queryAfterRelease = false
    }
    class StreamSettings(val device: SavedDevice) : PhoneModal()
    class DeviceInfo(val deviceId: String) : PhoneModal()
    class RenameDevice(val profileId: String?, val deviceId: String, name: String) : PhoneModal() {
        var name by mutableStateOf(name)
    }
    class RevokeDevice(val target: UiDeviceRevocation) : PhoneModal()

    class Connect(
        val targetName: String,
        val deviceId: String?,
        val partnerId: String?,
        val mode: DeviceMode,
        val path: ConnectPath,
        val lineId: String?,
        val natHard: Boolean,
        pathHint: String? = null,
    ) : PhoneModal() {
        var cancelling by mutableStateOf(false)
        var stage by mutableStateOf(0)
        var fail by mutableStateOf(false)
        var done by mutableStateOf(false)
        internal var pathHint by mutableStateOf(pathHint)
    }

    class Assist(val partnerId: String) : PhoneModal() {
        var owner by mutableStateOf<AssistOwner?>(null)
        var stage by mutableStateOf("source")
        var profileId by mutableStateOf<String?>(null)
        var code by mutableStateOf("")
        var url by mutableStateOf("")
        var key by mutableStateOf("")
        var pick by mutableStateOf<String?>(null)
    }

    class Recent : PhoneModal()
    class Favorites : PhoneModal() {
        var profileId by mutableStateOf<String?>(null)
    }
    class Settings : PhoneModal()
    class Privileges : PhoneModal()
    class Licenses : PhoneModal()
    class HowAdd : PhoneModal()
    class Scan : PhoneModal() {
        var found by mutableStateOf(false)
        var kind by mutableStateOf("server")
    }
}

/** 默认空态；preview必须显式提供UiSnapshot(preview = true)。 */
class PhoneUiState(private val scope: CoroutineScope, val actions: UiActions? = null, preview: UiSnapshot? = null) {
    var snapshot by mutableStateOf(preview?.also { require(it.preview) } ?: UiSnapshot())
        private set
    var tab by mutableStateOf(PhoneTab.Devices)
        private set
    var detailId by mutableStateOf<String?>(null)
        private set
    var session by mutableStateOf<PhoneSession?>(null)
        private set
    var systemDark by mutableStateOf(true)
    var dark: Boolean
        get() = when (snapshot.theme) { ThemeMode.Dark -> true; ThemeMode.Light -> false; ThemeMode.System -> systemDark }
        set(value) { perform(UiAction.SetTheme(if (value) ThemeMode.Dark else ThemeMode.Light)) }
    var autostart: Boolean
        get() = false
        set(value) { unavailable("开机自启") }
    // 兼容旧页面字段；认证状态只从store读取，旧赋值不能伪造登录。
    var officialLoggedIn: Boolean
        get() = snapshot.account.officialIdentity != null || snapshot.account.officialStored
        set(value) { if (!value) logoutOfficial() else unavailable("请使用账号登录动作") }
    var officialAccount: String
        get() = snapshot.account.officialIdentity?.username.orEmpty()
        set(value) { }
    var tsLoggedIn: Boolean
        get() = snapshot.tailscale.loggedIn
        set(value) { if (!value) logoutTailscale() else unavailable("请使用 Tailscale 授权动作") }
    val tsName get() = snapshot.tailscale.displayName
    val tsTailnet get() = if (snapshot.tailscale.reconnecting) "正在重连" else snapshot.tailscale.backendState
    val tsMachine get() = snapshot.tailscale.selfName ?: snapshot.account.localDevice?.name.orEmpty()
    /** 服务器列表只读投影；配置变更统一交给 SaveProfile。 */
    val servers: List<PhoneServer> get() = snapshot.phoneServers()
    var display: String
        get() = snapshot.account.pinnedIdentityId ?: "auto"
        set(value) { perform(UiAction.PinIdentity(value.takeUnless { it == "auto" })) }
    var routeMode: String
        get() = if (snapshot.connection.routes.selectedId == null) "auto" else "manual"
        set(value) { if (value == "auto") perform(UiAction.SelectRoute(null)) }
    var routeId: String?
        get() = snapshot.connection.routes.selectedId
        set(value) { perform(UiAction.SelectRoute(value)) }
    var filter by mutableStateOf("all")
    val collapsed = mutableStateMapOf<String, Boolean>()
    internal var assistHost by mutableStateOf<AssistHostState?>(null)
        private set
    internal val favoriteCodes = FavoriteCodes()
    var partnerId by mutableStateOf("")
    val host = HostState({ snapshot.hostProfile() }, { snapshot.nowMillis })
    val recent get() = snapshot.recentDevices().map {
        RecentEntry(it.name, deviceId = it.trustKey, path = snapshot.sourceKey(it.profileId), whenText = "最近连接")
    }
    val favorites: List<FavoriteEntry> get() = snapshot.partnerFavorites().map { FavoriteEntry(it.name, it.trustKey) }
    val modals: SnapshotStateList<PhoneModal> = mutableStateListOf()
    var toastMessage by mutableStateOf<ToastMessage?>(null)
        private set
    private var toastId = 0
    private val passwordHiders = mutableSetOf<() -> Unit>()
    internal fun registerPasswordHider(hide: () -> Unit) { passwordHiders.add(hide) }
    internal fun unregisterPasswordHider(hide: () -> Unit) { passwordHiders.remove(hide) }
    private fun invalidatePasswords() { passwordHiders.toList().forEach { it() }; passwordEpoch++ }
    var passwordEpoch by mutableStateOf(0)
        private set
    var assistTarget by mutableStateOf<SavedDevice?>(null)
        private set
    var actionError by mutableStateOf<String?>(null)
        private set
    val latencies get() = lines().mapNotNull { line -> line.base?.let { line.id to it } }.toMap()
    internal val routeHistory = RouteLatencyHistory()
    val officialLines get() = lines().filter { it.src == SourceKind.Official }
    val tsLines get() = lines().filter { it.src == SourceKind.Tailscale }
    val devices get() = snapshot.phoneDevices()
    val partners = emptyList<PhonePartner>()
    val filters = listOf(Triple("all", "全部设备", "devices"), Triple("official", "官方账号", "official"),
        Triple("server", "自有服务器", "server"), Triple("ts", "Tailscale", "ts"))

    fun perform(action: UiAction, onResult: (UiResult) -> Unit = {}) {
        if (action.clearsPhonePassword()) invalidatePasswords()
        actionError = null
        val immediate = action is UiAction.ConnectDevice || action == UiAction.Stop
        scope.launch(start = if (immediate) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
            val result = actions?.dispatch(action) ?: UiResult.Unavailable("当前页面未连接运行时")
            actions?.state?.value?.let(::applySnapshot)
            if (result is UiResult.Unavailable) {
                if (action !is UiAction.IssueAssistCode && action !is UiAction.Assist) actionError = result.reason
                if (action !is UiAction.ConnectDevice || snapshot.pendingConnection == null) toast(result.reason)
            }
            onResult(result)
        }
        if (immediate) actions?.state?.value?.let(::applySnapshot)
    }
    fun submit(modal: PhoneModal, action: UiAction, completed: () -> Unit = {}) {
        if (modal.pending || modal.closing) return
        modal.pending = true
        modal.error = null
        perform(action) { result ->
            modal.pending = false
            if (modal !in modals || modal.closing) return@perform
            when (result) {
                is UiResult.Unavailable -> if (action !is UiAction.Assist) modal.error = result.reason
                is UiResult.Completed -> completed()
                is UiResult.Accepted -> Unit
            }
        }
    }
    fun applySnapshot(value: UiSnapshot) {
        routeHistory.record(value)
        if (snapshot.account.controls.mapValues { it.value.assistOwner() } !=
            value.account.controls.mapValues { it.value.assistOwner() } ||
            snapshot.account.identities.map { it.id to it.accountId }.toSet() !=
            value.account.identities.map { it.id to it.accountId }.toSet()) favoriteCodes.clear()
        favoriteCodes.retain(value)
        // 选线后弹窗已关闭，连接和媒体启动的异步失败只在首次出现时提示。
        if (tab == PhoneTab.Assist && value.pendingConnection == null && top() !is PhoneModal.Connect) {
            val failure = value.media.notice?.takeIf { it != snapshot.media.notice && it != snapshot.connection.notice }
                ?: value.connection.notice?.takeIf { it != snapshot.connection.notice && it != snapshot.media.notice }
            if (failure != null) toast(failure.message)
        }
        snapshot = value
        modals.filterIsInstance<PhoneModal.Assist>().filter { it.owner != null &&
            (value.account.controls[it.profileId]?.assistOwner() != it.owner ||
                value.assistanceProfiles().none { identity -> identity.id == it.profileId }) }.forEach(::finishDismiss)
        assistHost = assistHost.reconcileHost(value) { action, done -> perform(action, onResult = done) }
        if (value.hostProtected) modals.toList().forEach(::finishDismiss)
        val openedDetail = detailId
        if (openedDetail != null && value.account.loaded && !value.account.busy && devices.none { it.id == openedDetail }) {
            closeDetail()
        }
        modals.filterIsInstance<PhoneModal.ConnectRoute>().forEach { picker ->
            if (picker.pick == null && !value.connection.routesBusy) picker.pick = defaultPick(picker.deviceId)
        }
        (top() as? PhoneModal.ConnectRoute)?.let(::refreshExpiredConnectRoutes)
        val connect = top() as? PhoneModal.Connect
        connect?.let {
            val stage = value.connectionStage()
            it.stage = if (value.connectionFailure()) maxOf(it.stage, stage) else stage
            it.fail = it.fail || value.connectionFailure(); it.done = value.streaming
            value.connection.confirmedConnectionPathHint(it.lineId)?.let { hint -> it.pathHint = hint }
            if (it.cancelling) {
                val failure = value.connection.notice?.message ?: value.media.notice?.message
                if (failure != null && !value.connection.busy && !value.media.stopBusy) {
                    it.pending = false; it.cancelling = false; it.fail = true; it.error = failure
                } else if (value.connection.phase == LinkPhase.Idle && !value.connection.busy && !value.media.retainsResources) {
                    it.pending = false; closeAll()
                }
            }
        }
        val auth = value.media.authorization
        if (value.liveClient && auth != null) {
            val target = value.projectDevices().firstOrNull { it.device.id == auth.peerDeviceId &&
                it.device.profileId == (if (auth.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else auth.profileId) }
            session = PhoneSession(target?.device?.name ?: auth.peerDeviceId, target?.key,
                value.connection.activeRouteName ?: value.connection.activePath.orEmpty(), auth.routeId,
                value.connection.activePath?.contains("relay", true) == true,
                if (value.mode == UiSessionMode.View) DeviceMode.View else DeviceMode.Control, auth.sessionId)
            if (connect != null && !connect.closing && !connect.cancelling && value.streaming) closeAll()
        } else session = value.pendingConnection?.let { pending ->
            PhoneSession(pending.device.name, pending.device.trustKey, "正在连接", null, false,
                if (pending.mode == UiSessionMode.View) DeviceMode.View else DeviceMode.Control)
        }
    }
    fun selectTab(next: PhoneTab) { invalidatePasswords(); tab = next; detailId = null }
    fun openDevice(id: String) {
        if (devices.any { it.id == id && it.local }) return
        if (devices.none { it.id == id }) return
        detailId = id
        resolveDevice(id)?.let { if (!snapshot.isLocalDevice(it) && !snapshot.media.retainsResources) perform(UiAction.Discover(it)) }
    }
    fun closeDetail() { detailId = null }
    fun push(modal: PhoneModal) {
        invalidatePasswords()
        modals.add(modal)
        if (modal is PhoneModal.ConnectRoute) {
            modal.pick = null
            resolveDevice(modal.deviceId)?.let { device ->
                val sameDiscovery = snapshot.connection.routesBusy && snapshot.connection.selectedDevice?.trustKey == device.trustKey
                modal.queryAfterRelease = snapshot.media.retainsResources
                if (!modal.queryAfterRelease && !sameDiscovery) queryConnectRoutes(modal, device)
            }
        }
    }
    fun pop() {
        val modal = top() ?: return
        if (modal.closing) return
        if (modal is PhoneModal.Scan || modal is PhoneModal.Privileges) { finishDismiss(modal); return }
        if (modal is PhoneModal.ConnectRoute) perform(UiAction.CancelDiscovery(modal.deviceId))
        if (modal is PhoneModal.Connect) {
            if (modal.pending) return
            if (modal.fail && snapshot.connection.phase in listOf(LinkPhase.Idle, LinkPhase.Failed) &&
                !snapshot.connection.busy && !snapshot.media.retainsResources) {
                closeAll()
                return
            }
            modal.cancelling = true; modal.pending = true; modal.error = null
            perform(UiAction.Stop) { result ->
                if (result is UiResult.Unavailable) {
                    modal.pending = false; modal.cancelling = false; modal.error = result.reason
                }
            }
            return
        }
        clearPhoneSecrets(modal)
        invalidatePasswords()
        modal.closing = true
    }
    fun finishDismiss(modal: PhoneModal) { clearPhoneSecrets(modal); modals.remove(modal) }
    fun closeAll() {
        val modal = top()
        modals.filter { it !== modal }.toList().forEach(::finishDismiss)
        if (modal != null) { clearPhoneSecrets(modal); modal.closing = true }
        invalidatePasswords()
    }
    fun finishRegistration(modal: PhoneModal.RegisterAccount) {
        if (top() !== modal) return
        when (val parent = modals.getOrNull(modals.lastIndex - 1)) {
            is PhoneModal.LoginOfficial -> { parent.account = modal.draft.username.trim(); parent.password = "" }
            is PhoneModal.LoginServer -> { parent.account = modal.draft.username.trim(); parent.password = "" }
            is PhoneModal.AddServer -> { parent.username = modal.draft.username.trim(); parent.pwd = "" }
            else -> Unit
        }
        clearPhoneSecrets(modal)
        invalidatePasswords()
        modal.closing = true
        toast("账号已创建，请登录")
    }
    fun finishLogin(modal: PhoneModal) {
        if (top() !== modal) return
        modals.filterIsInstance<PhoneModal.LoginPick>().toList().forEach(::finishDismiss)
        clearPhoneSecrets(modal)
        modal.closing = true
    }
    fun top(): PhoneModal? = modals.lastOrNull()
    fun toast(text: String) { toastMessage = ToastMessage(++toastId, text) }
    fun dismissToast(id: Int) { if (toastMessage?.id == id) toastMessage = null }
    private fun unavailable(feature: String) { toast("$feature 当前尚未接入") }
    fun lines(): List<PhoneLine> = snapshot.phoneLines()
    fun line(id: String): PhoneLine? = lines().firstOrNull { it.id == id }
    fun autoLine(): PhoneLine? {
        val available = lines().filter { it.ok }
        return available.firstOrNull { it.id == snapshot.fastestCandidate(available.map(PhoneLine::id)) }
            ?: snapshot.connection.routes.copy(selectedId = null).effective(snapshot.connection.routeTarget, snapshot.nowMillis)?.let { line(it.id) }?.takeIf { it.ok }
    }
    fun isAuto(): Boolean = snapshot.connection.routes.selectedId == null
    fun currentLine(): PhoneLine? = if (isAuto()) autoLine() else line(routeId.orEmpty())?.takeIf { it.ok }
    fun identities(): List<PhoneIdentity> = snapshot.phoneIdentities()
    fun shownIdentity(): PhoneIdentity? = identities().let { identities ->
        identities.firstOrNull { it.key == snapshot.account.pinnedIdentityId } ?: identities.firstOrNull()
    }
    fun srcOk(key: String): Boolean = when { key == "official" -> officialLoggedIn; key == "ts" -> tsLoggedIn
        else -> servers.any { "server:${it.id}" == key && it.loggedIn } }
    fun visibleDevices(): List<PhoneDevice> = devices
    fun matchFilter(device: PhoneDevice): Boolean = filter == "all" || !device.local && device.via.any { it == filter || filter == "server" && it.startsWith("server:") }
    fun accountName(key: String): String = snapshot.account.identities.firstOrNull { it.rememberedAt(snapshot.nowMillis / 1000) && snapshot.sourceKey(it.id) == key }?.username.orEmpty()
    fun hostOf(url: String): String = url.removePrefix("https://").removePrefix("http://").substringBefore("/")
    fun latOf(line: PhoneLine?): Int? = line?.base
    fun level(ms: Int?): String = when { ms == null -> "off"; ms <= 60 -> "good"; ms <= 120 -> "fair"; else -> "poor" }
    fun levelText(level: String): String = when (level) { "good" -> "流畅"; "fair" -> "一般"; "poor" -> "较差"; else -> "待测速" }
    fun lineMeta(line: PhoneLine): String = snapshot.routeSummaryFor(line.id, line.srcKey)
    fun sampleLatency() { /* 兼容旧定时调用；实际测量必须由动作发起。 */ }
    fun updateServer(id: String, change: (PhoneServer) -> PhoneServer) { unavailable("请使用服务器配置或登录动作") }
    fun logoutOfficial() { snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }?.let { perform(UiAction.Logout(it.id)) } }
    fun logoutTailscale() { perform(UiAction.LogoutTailscale) }
    fun logoutAll() { perform(UiAction.LogoutAll) }
    fun hostHome(): String? = snapshot.hostProfile()?.let { profile -> snapshot.account.profiles.firstOrNull { it.id == profile.profileId }?.name }
    fun addRecent(entry: RecentEntry) { /* 仅由运行时在真实首帧后记录最近连接。 */ }
    fun findPartner(id: String): PhonePartner = PhonePartner(id, "待查询真实线路", PartnerHome.Official, id)
    fun normalizeId(id: String): String = id.trim()
    fun formatId(id: String): String = id.trim()
    fun fpGroups(fp: String): List<String> = fp.filter { it.isDigit() || it.uppercaseChar() in 'A'..'F' }.uppercase().chunked(4)
    fun addServer(name: String, url: String, fp: String, login: Boolean): PhoneServer {
        unavailable("请使用 SaveProfile 后按真实 profile 登录")
        return PhoneServer("", name, url, fp, false, false, false, false, null)
    }
    fun removeServer(id: String) { perform(UiAction.RemoveProfile(id)) }
    fun routeForLine(line: PhoneLine): ConnectPath = ConnectPath(line.name, line.src.label, line.src,
        listOf("查询线路", "建立加密连接", "准备远程画面", "画面已连接"), false, "")
    internal fun queryConnectRoutes(modal: PhoneModal.ConnectRoute, device: SavedDevice) {
        if (top() !== modal || modal.closing || modal.pending) return
        modal.pick = null
        submit(modal, UiAction.Discover(device))
    }

    private fun refreshExpiredConnectRoutes(modal: PhoneModal.ConnectRoute) {
        if (actions == null || modal.closing || modal.pending || snapshot.media.retainsResources || !snapshot.connection.canStart) return
        val device = resolveDevice(modal.deviceId) ?: return
        if (modal.queryAfterRelease) {
            modal.queryAfterRelease = false
            queryConnectRoutes(modal, device)
            return
        }
        val candidates = snapshot.phoneRoutesFor(device).filter { it.available && it.expiresAt != null }
        if (candidates.any { it.usableAt(snapshot.nowMillis) }) return
        val expired = candidates.firstOrNull() ?: return
        if (modal.refreshedExpiredRouteId == expired.id) return
        modal.refreshedExpiredRouteId = expired.id
        queryConnectRoutes(modal, device)
    }

    fun startConnect(targetName: String, deviceId: String?, partnerId: String? = null, mode: DeviceMode,
        line: PhoneLine? = null, path: ConnectPath? = null, natHard: Boolean = false) {
        if (mode !in listOf(DeviceMode.Control, DeviceMode.View)) { unavailable(mode.label); return }
        val device = deviceId?.let(::resolveDevice)
        if (device == null || line == null || !snapshot.phoneCanConnect(device, line.id)) { unavailable("请查询并确认目标的真实线路"); return }
        val picker = (top() as? PhoneModal.ConnectRoute)?.takeIf { it.deviceId == device.trustKey }
        val modal = PhoneModal.Connect(
            targetName, deviceId, partnerId, mode, routeForLine(line), line.id, false,
            pathHint = snapshot.connection.selectedConnectionPathHint(line.id),
        )
        push(modal)
        perform(UiAction.Connect(device, line.id, if (mode == DeviceMode.View) UiSessionMode.View else UiSessionMode.Control, true)) {
            if (it is UiResult.Unavailable) {
                if (it.code == "route_expired" && picker != null && top() === modal && !modal.cancelling && !modal.closing) {
                    finishDismiss(modal)
                    picker.refreshedExpiredRouteId = line.id
                    queryConnectRoutes(picker, device)
                } else {
                    modal.fail = true
                    modal.error = it.reason
                }
            } else {
                // 动作排队期间的重组可能投影旧失败；以本次 Connect 返回后的实际状态为准。
                modal.fail = snapshot.connectionFailure()
            }
        }
    }
    fun enterSession(modal: PhoneModal.Connect) { if (snapshot.liveClient) applySnapshot(snapshot) }
    fun closeSession() { perform(UiAction.Stop) }
    fun failSwitch(deviceId: String?, mode: DeviceMode) {
        val target = deviceId?.let(::resolveDevice) ?: return
        val modal = top() ?: return
        if (modal.pending) return
        modal.pending = true
        perform(UiAction.PrepareReconnect(target, mode.uiMode())) { result ->
            modal.pending = false
            if (modal !in modals || modal.closing) return@perform
            if (result is UiResult.Unavailable) modal.error = result.reason
            else {
                closeAll()
                modals.add(PhoneModal.ConnectRoute(target.trustKey, mode, null))
            }
        }
    }

    fun resolveDevice(key: String): SavedDevice? = snapshot.savedDevice(key) ?: assistTarget?.takeIf { it.trustKey == key }
    fun defaultPick(deviceId: String): String? = resolveDevice(deviceId)?.let { target ->
        snapshot.phoneRoutesFor(target).let { routes ->
            routes.firstOrNull { it.id == snapshot.connection.routes.selectedId && it.usableAt(snapshot.nowMillis) }
                ?: routes.firstOrNull { it.id == snapshot.fastestCandidate(routes.map { route -> route.id }) }
                ?: routes.firstOrNull { it.id == snapshot.connection.routes.copy(selectedId = null).effective(target.id, snapshot.nowMillis)?.id }
        }?.id
    }
    fun reachableLines(device: PhoneDevice): List<PhoneLine> = resolveDevice(device.id)?.let { target ->
        val ids = snapshot.phoneRoutesFor(target).filter { it.usableAt(snapshot.nowMillis) }.map { it.id }
        lines().filter { it.ok && it.id in ids }
    }.orEmpty()
    fun boundKeys(device: PhoneDevice): List<String> = device.via
    fun startAssistLookup(id: String, source: String? = null): PhoneModal.Assist {
        val form = PhoneModal.Assist(id.trim())
        if (!form.partnerId.matches(Regex("[0-9]{9}"))) {
            form.profileId = snapshot.orderedIdentities().singleOrNull { it.source != IdentitySource.Tailscale }?.id
            toast("请输入九位设备 ID")
            return form
        }
        val resolved = snapshot.resolveAssistSource(form.partnerId, source)
        resolved.error?.let { toast(it); return form }
        partnerId = form.partnerId
        bindAssist(form, resolved.owner)
        push(form)
        return form
    }

    internal fun bindAssist(form: PhoneModal.Assist, source: AssistOwner?) {
        form.owner = source
        form.profileId = source?.profile
        form.code = snapshot.partnerFavorites().firstOrNull { it.id == form.partnerId && it.profileId == source?.profile }
            ?.let(favoriteCodes::read).orEmpty()
    }

    fun discoverAssist(modal: PhoneModal.Assist) {
        val target = snapshot.phoneAssistTarget(modal.partnerId, modal.profileId)
        if (target == null) { modal.error = "请选择已登录的来源账号并填写设备 ID"; return }
        assistTarget = target
        val picker = PhoneModal.ConnectRoute(target.trustKey, DeviceMode.Control, null)
        push(picker)
    }
    fun startTailscaleWait(modal: PhoneModal.LoginTs) {
        modal.waiting = true
        submit(modal, UiAction.LoginTailscale)
    }
    fun openScan(kind: String = "server") { push(PhoneModal.Scan().apply { this.kind = kind }) }
}
