// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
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
    val noShare: Boolean = false,
    val via: List<String>,
    val did: String,
    val seen: String? = null,
    val natHard: Boolean = false,
    val profileId: String? = null,
    val platform: String = "unknown",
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
}

class HostState(private val profile: () -> ControlProfile? = { null }, private val now: () -> Long = { 0 },
    private val listen: (Boolean) -> Unit = {}) {
    var allow: Boolean
        get() = profile()?.listeningAt(now() / 1000) == true
        set(value) { listen(value) }
    val id: String get() = profile()?.deviceId.orEmpty()
    val code: String get() = ""
    var show by mutableStateOf(false)
}

sealed class PhoneModal {
    class LoginPick : PhoneModal()
    class LoginOfficial : PhoneModal() {
        var account by mutableStateOf("")
        var password by mutableStateOf("")
        var error by mutableStateOf<String?>(null)
    }

    class OfficialDetail : PhoneModal()
    class LoginTs : PhoneModal() {
        var waiting by mutableStateOf(false)
        var keyMode by mutableStateOf(false)
        var key by mutableStateOf("")
        var error by mutableStateOf<String?>(null)
    }

    class TsDetail : PhoneModal()
    class AddServer : PhoneModal() {
        var step by mutableStateOf(1)
        var url by mutableStateOf("")
        var fp by mutableStateOf("")
        var name by mutableStateOf("")
        var pwd by mutableStateOf("")
        var error by mutableStateOf<String?>(null)
    }

    class ServerDetail(val id: String) : PhoneModal()
    class Account : PhoneModal()
    class DisplayPick : PhoneModal()
    class FilterPick : PhoneModal()
    class RoutePick : PhoneModal()
    class ConnectRoute(val deviceId: String, val mode: DeviceMode, initialPick: String?) : PhoneModal() {
        var pick by mutableStateOf(initialPick)
    }
    class DeviceInfo(val deviceId: String) : PhoneModal()

    class Connect(
        val targetName: String,
        val deviceId: String?,
        val partnerId: String?,
        val mode: DeviceMode,
        val path: ConnectPath,
        val lineId: String?,
        val natHard: Boolean,
    ) : PhoneModal() {
        var stage by mutableStateOf(0)
        var fail by mutableStateOf(false)
        var done by mutableStateOf(false)
        var relay by mutableStateOf(false)
    }

    class Assist(val partnerId: String) : PhoneModal() {
        var stage by mutableStateOf("lookup")
        var code by mutableStateOf("")
        var url by mutableStateOf("")
        var key by mutableStateOf("")
        var pick by mutableStateOf<String?>(null)
        var error by mutableStateOf<String?>(null)
    }

    class Recent : PhoneModal()
    class Favorites : PhoneModal()
    class Settings : PhoneModal()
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
        get() = snapshot.orderedIdentities().any { it.source == IdentitySource.Official }
        set(value) { if (!value) logoutOfficial() else unavailable("请使用账号登录动作") }
    var officialAccount: String
        get() = snapshot.orderedIdentities().firstOrNull { it.source == IdentitySource.Official }?.username.orEmpty()
        set(value) { }
    var tsLoggedIn: Boolean
        get() = snapshot.tailscale.loggedIn
        set(value) { if (!value) logoutTailscale() else unavailable("请使用 Tailscale 授权动作") }
    val tsName get() = snapshot.tailscale.displayName
    val tsTailnet get() = snapshot.tailscale.backendState
    val tsMachine get() = snapshot.account.localDevice?.name.orEmpty()
    /** 旧页面可读字段；写入副本不影响真实配置，B/C应调用SaveProfile。 */
    val servers: MutableList<PhoneServer> get() = snapshot.phoneServers().toMutableList()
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
    var partnerId by mutableStateOf("")
    val host = HostState({ snapshot.hostProfile() }, { snapshot.nowMillis }) { enabled ->
        snapshot.hostProfile()?.let { perform(UiAction.Listen(it.profileId, enabled)) }
            ?: unavailable("请先登录并注册本机")
    }
    val recent get() = snapshot.library.devices.filter { it.lastConnectedAt != null }.map {
        RecentEntry(it.name, deviceId = it.trustKey, path = snapshot.sourceKey(it.profileId), whenText = "最近连接")
    }
    val favorites: MutableList<FavoriteEntry> get() = snapshot.library.devices.filter { it.favorite }.map { FavoriteEntry(it.name, it.trustKey) }.toMutableList()
    val modals: SnapshotStateList<PhoneModal> = mutableStateListOf()
    var toastMessage by mutableStateOf<ToastMessage?>(null)
        private set
    private var toastId = 0
    val measuring get() = snapshot.account.busy || snapshot.connection.routesBusy || snapshot.tailscale.busy
    val latencies get() = lines().mapNotNull { line -> line.base?.let { line.id to it } }.toMap()
    val histories = mutableStateMapOf<String, List<Int>>()
    val officialLines get() = lines().filter { it.src == SourceKind.Official }
    val tsLines get() = lines().filter { it.src == SourceKind.Tailscale }
    val devices get() = snapshot.phoneDevices()
    val partners = emptyList<PhonePartner>()
    val sampleCred = Triple("", "", "")
    val filters = listOf(Triple("all", "全部设备", "devices"), Triple("official", "官方账号", "official"),
        Triple("server", "自有服务器", "server"), Triple("ts", "Tailscale", "ts"))

    fun perform(action: UiAction, onResult: (UiResult) -> Unit = {}) {
        scope.launch {
            val result = actions?.dispatch(action) ?: UiResult.Unavailable("当前页面未连接运行时")
            toast(result.message()); onResult(result)
        }
    }
    fun applySnapshot(value: UiSnapshot) {
        snapshot = value
        modals.filterIsInstance<PhoneModal.ConnectRoute>().forEach { picker ->
            if (picker.pick == null) picker.pick = defaultPick(picker.deviceId)
        }
        val connect = modals.lastOrNull() as? PhoneModal.Connect
        connect?.let { it.stage = value.connectionStage(); it.fail = it.fail || value.connectionFailure(); it.done = value.streaming
            it.relay = value.connection.activePath?.contains("relay", ignoreCase = true) == true }
        val auth = value.media.authorization
        if (value.liveClient && auth != null) {
            val target = value.projectDevices().firstOrNull { it.device.id == auth.peerDeviceId &&
                it.device.profileId == (if (auth.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else auth.profileId) }
            session = PhoneSession(target?.device?.name ?: auth.peerDeviceId, target?.key,
                value.connection.activeRouteName ?: value.connection.activePath.orEmpty(), auth.routeId,
                value.connection.activePath?.contains("relay", true) == true,
                if (value.mode == UiSessionMode.View) DeviceMode.View else DeviceMode.Control, auth.sessionId)
            if (connect != null) modals.remove(connect)
        } else if (!value.media.retainsResources) session = null
    }
    fun selectTab(next: PhoneTab) { tab = next; detailId = null }
    fun openDevice(id: String) { detailId = id; snapshot.savedDevice(id)?.let { perform(UiAction.Discover(it)) } }
    fun closeDetail() { detailId = null }
    fun push(modal: PhoneModal) {
        modals.add(modal)
        if (modal is PhoneModal.ConnectRoute) snapshot.savedDevice(modal.deviceId)?.let { perform(UiAction.Discover(it)) }
    }
    fun pop() {
        if (top() is PhoneModal.Connect) perform(UiAction.Stop)
        if (modals.isNotEmpty()) modals.removeAt(modals.lastIndex)
    }
    fun closeAll() { modals.clear() }
    fun top(): PhoneModal? = modals.lastOrNull()
    fun toast(text: String) { toastMessage = ToastMessage(++toastId, text) }
    fun dismissToast(id: Int) { if (toastMessage?.id == id) toastMessage = null }
    private fun unavailable(feature: String) { toast("$feature 当前尚未接入") }
    fun lines(): List<PhoneLine> = snapshot.phoneLines()
    fun line(id: String): PhoneLine? = lines().firstOrNull { it.id == id }
    fun autoLine(): PhoneLine? = snapshot.connection.routes.copy(selectedId = null).effective(snapshot.connection.routeTarget, snapshot.nowMillis)?.let { line(it.id) }?.takeIf { it.ok }
    fun isAuto(): Boolean = snapshot.connection.routes.selectedId == null
    fun currentLine(): PhoneLine? = snapshot.connection.routes.effective(snapshot.connection.routeTarget, snapshot.nowMillis)?.let { line(it.id) }
    fun identities(): List<PhoneIdentity> = snapshot.phoneIdentities()
    fun shownIdentity(): PhoneIdentity? = identities().firstOrNull { it.key == snapshot.account.displayIdentity?.id }
    fun srcOk(key: String): Boolean = when { key == "official" -> officialLoggedIn; key == "ts" -> tsLoggedIn
        else -> servers.any { "server:${it.id}" == key && it.loggedIn } }
    fun visibleDevices(): List<PhoneDevice> = devices
    fun matchFilter(device: PhoneDevice): Boolean = filter == "all" || device.via.any { it == filter || filter == "server" && it.startsWith("server:") }
    fun accountName(key: String): String = snapshot.orderedIdentities().firstOrNull { snapshot.sourceKey(it.id) == key }?.username.orEmpty()
    fun hostOf(url: String): String = url.removePrefix("https://").removePrefix("http://").substringBefore("/")
    fun latOf(line: PhoneLine?): Int? = line?.base
    fun level(ms: Int?): String = when { ms == null -> "off"; ms <= 60 -> "good"; ms <= 120 -> "fair"; else -> "poor" }
    fun levelText(level: String): String = when (level) { "good" -> "流畅"; "fair" -> "一般"; "poor" -> "较差"; else -> "待测速" }
    fun lineMeta(line: PhoneLine): String = "${line.sub} · ${line.latencyLabel}"
    fun sampleLatency() { /* 兼容旧定时调用；实际测量必须由动作发起。 */ }
    fun remeasure() { snapshot.account.profiles.forEach { perform(UiAction.MeasureServer(it.id)) } }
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
        listOf("查询真实线路", "等待伙伴批准", "媒体授权与画面准备", "首帧已呈现"), false, "")
    fun startConnect(targetName: String, deviceId: String?, partnerId: String? = null, mode: DeviceMode,
        line: PhoneLine? = null, path: ConnectPath? = null, natHard: Boolean = false) {
        if (mode !in listOf(DeviceMode.Control, DeviceMode.View)) { unavailable(mode.label); return }
        val device = deviceId?.let { snapshot.savedDevice(it) }
        if (device == null || line == null) { unavailable("请查询并确认目标的真实线路"); return }
        val modal = PhoneModal.Connect(targetName, deviceId, partnerId, mode, routeForLine(line), line.id, false)
        modals.add(modal)
        perform(UiAction.Connect(device, line.id, if (mode == DeviceMode.View) UiSessionMode.View else UiSessionMode.Control, true)) {
            if (it is UiResult.Unavailable) modal.fail = true
        }
    }
    fun enterSession(modal: PhoneModal.Connect) { if (snapshot.liveClient) applySnapshot(snapshot) }
    fun closeSession() { perform(UiAction.Stop) }
    fun failSwitch(deviceId: String?, mode: DeviceMode) {
        perform(UiAction.Stop); closeAll()
        if (deviceId != null) push(PhoneModal.ConnectRoute(deviceId, mode, defaultPick(deviceId))) else push(PhoneModal.RoutePick())
    }
    fun defaultPick(deviceId: String): String? = devices.firstOrNull { it.id == deviceId }?.let { reachableLines(it).firstOrNull()?.id }
    fun reachableLines(device: PhoneDevice): List<PhoneLine> = lines().filter { it.ok && it.targetDeviceId == device.did && device.via.contains(it.srcKey) }
    fun boundKeys(device: PhoneDevice): List<String> = device.via
    fun startAssistLookup(id: String): PhoneModal.Assist = PhoneModal.Assist(id).also {
        it.error = "请先选择来源账号，再查询目标真实线路"; modals.add(it)
    }
    fun startTailscaleWait(modal: PhoneModal.LoginTs) {
        modal.waiting = true
        perform(UiAction.LoginTailscale) { modal.waiting = false; modal.error = (it as? UiResult.Unavailable)?.reason }
    }
    fun refreshHostCode() { unavailable("验证码刷新；当前使用明确批准的协助会话") }
    fun openScan(kind: String = "server") { push(PhoneModal.Scan().apply { this.kind = kind }) }
}
