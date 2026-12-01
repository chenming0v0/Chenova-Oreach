// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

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
)

data class ToastMessage(val id: Int, val text: String)

/** 平台返回键接到界面上的回调；返回 true 表示界面已经消费。 */
class PhoneBackController {
    var handler: (() -> Boolean)? = null
}

class HostState {
    var allow by mutableStateOf(true)
    var id by mutableStateOf("590 276 318")
    var code by mutableStateOf("k7m2q9")
    var show by mutableStateOf(false)
}

sealed class PhoneModal {
    class LoginPick : PhoneModal()
    class LoginOfficial : PhoneModal() {
        var account by mutableStateOf("chenming0v0")
        var password by mutableStateOf("mofo-jp-2026")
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

class PhoneUiState(private val scope: CoroutineScope) {
    var tab by mutableStateOf(PhoneTab.Devices)
        private set
    var detailId by mutableStateOf<String?>(null)
        private set
    var session by mutableStateOf<PhoneSession?>(null)
        private set
    var dark by mutableStateOf(true)
    var autostart by mutableStateOf(false)

    var officialLoggedIn by mutableStateOf(true)
    var officialAccount by mutableStateOf("chenming0v0")
    var tsLoggedIn by mutableStateOf(true)
    var tsName by mutableStateOf("chenming@github")
    var tsTailnet by mutableStateOf("tail3f8c2.ts.net")
    var tsMachine by mutableStateOf("chengming-pc")
    val servers = mutableStateListOf<PhoneServer>().apply {
        addAll(
            listOf(
                PhoneServer(
                    id = "nas", name = "chen-nas", url = "https://203.0.113.24:8443",
                    fp = "A1F39C2E7B40D81566EA03CF92B74E1D5C08F2A9B61E7734C9D02F8B4A16E35C",
                    loggedIn = true, online = true, relay = true, fed = true, base = 36,
                ),
                PhoneServer(
                    id = "gz", name = "gz-vps", url = "https://gz.chenming.dev",
                    fp = "5E21B0C7D9A4136F8E02CC4791BD5A3E60F7182D9C4B0EA35F6D21C8B7E9A044",
                    loggedIn = true, online = true, relay = true, fed = false, base = 47,
                ),
                PhoneServer(
                    id = "la", name = "la-relay", url = "https://198.51.100.7:8443",
                    fp = "0C9D4E7A21B58F36D1E0A9C47B2F6E8135D0C2A97F4B6E1D38A5C0F92E7B4D16",
                    loggedIn = true, online = false, relay = true, fed = false, base = null,
                ),
            ),
        )
    }

    var display by mutableStateOf("auto")
    var routeMode by mutableStateOf("auto")
    var routeId by mutableStateOf<String?>(null)
    var filter by mutableStateOf("all")
    val collapsed = mutableStateMapOf<String, Boolean>()

    var partnerId by mutableStateOf("")
    val host = HostState()
    val recent = mutableStateListOf<RecentEntry>().apply {
        addAll(
            listOf(
                RecentEntry("CHENGMING", deviceId = "d1", path = "东京 01", whenText = "今天 09:12"),
                RecentEntry("小李的台式机", partnerId = "715 203 846", path = "官方转交 · li-home 中转", whenText = "昨天 21:40"),
                RecentEntry("老爸的电脑", partnerId = "482 913 557", path = "东京 02", whenText = "11 月 26 日"),
            ),
        )
    }
    val favorites = mutableStateListOf<FavoriteEntry>().apply {
        addAll(listOf(FavoriteEntry("老爸的电脑", "482 913 557"), FavoriteEntry("工作室主机", "306 559 120")))
    }

    val modals: SnapshotStateList<PhoneModal> = mutableStateListOf()
    var toastMessage by mutableStateOf<ToastMessage?>(null)
        private set
    private var toastId = 0
    var measuring by mutableStateOf(false)
        private set

    val latencies = mutableStateMapOf<String, Int>()
    val histories = mutableStateMapOf<String, List<Int>>()
    private var serverSeq = 1

    val officialLines = listOf(
        PhoneLine("off-tyo1", "东京 01", "日本 · 打洞判定", 31, SourceKind.Official, "official", true),
        PhoneLine("off-tyo2", "东京 02", "日本 · 打洞判定", 44, SourceKind.Official, "official", true),
        PhoneLine("off-osa1", "大阪 01", "日本 · 打洞判定", 58, SourceKind.Official, "official", true),
    )

    val tsLines = listOf(
        PhoneLine("ts-direct", "直连优先", "WireGuard 点对点，打不通时走最近 DERP", 41, SourceKind.Tailscale, "ts", true),
        PhoneLine("ts-tok", "DERP 东京", "Tailscale 中转", 62, SourceKind.Tailscale, "ts", true),
        PhoneLine("ts-hkg", "DERP 香港", "Tailscale 中转", 79, SourceKind.Tailscale, "ts", true),
        PhoneLine("ts-sin", "DERP 新加坡", "Tailscale 中转", 136, SourceKind.Tailscale, "ts", true),
    )

    val devices = listOf(
        PhoneDevice("d1", "CHENGMING", DeviceOs.Windows, true, shot = true, via = listOf("official", "ts", "server:nas"), did = "214 556 803"),
        PhoneDevice("d2", "Redmi K60", DeviceOs.Android, true, via = listOf("ts", "official"), did = "100.88.14.6"),
        PhoneDevice("d3", "办公室电脑", DeviceOs.Windows, true, natHard = true, via = listOf("official", "server:nas"), did = "388 102 947"),
        PhoneDevice("d4", "DESKTOP-BD20AD8", DeviceOs.Windows, false, via = listOf("official"), did = "507 331 218", seen = "3 天前在线"),
        PhoneDevice("d5", "辰林手表", DeviceOs.Android, false, noShare = true, via = listOf("ts"), did = "100.71.3.22", seen = "昨天在线"),
        PhoneDevice("d6", "联想小新 Pad Pro 12.7", DeviceOs.Android, false, via = listOf("official", "ts"), did = "615 240 093", seen = "5 天前在线"),
    )

    val partners = listOf(
        PhonePartner("482 913 557", "对方在官方", PartnerHome.Official, "老爸的电脑"),
        PhonePartner("715 203 846", "对方自建·开转交", PartnerHome.Fed, "小李的台式机", natHard = true, server = "li-home",
            fp = "3D7A0C91E4B2586F1A9C03DE7B8245F6C0E19A3B7D5F2C8E4A6B1D09F3C7E258"),
        PhonePartner("306 559 120", "对方自建·没开", PartnerHome.Private, "工作室主机", server = "zhang-vps"),
    )

    val sampleCred = Triple("https://home.chenming.dev:8443", "9B3C0E71A4D25F8862CE19B0D7A3F5146E8D0B29C7A1F35E4D6B8022C1E9F7A3", "home-relay")

    val filters = listOf(
        Triple("all", "全部设备", "devices"),
        Triple("official", "官方账号", "official"),
        Triple("server", "自有服务器", "server"),
        Triple("ts", "Tailscale", "ts"),
    )

    init {
        lines().forEach { line ->
            if (line.base != null) {
                latencies[line.id] = line.base
                histories[line.id] = List(14) { index -> (line.base + ((index * 7) % 9) - 4).coerceAtLeast(3) }
            }
        }
    }

    fun selectTab(next: PhoneTab) {
        tab = next
        detailId = null
    }

    fun openDevice(id: String) {
        detailId = id
    }

    fun closeDetail() {
        detailId = null
    }

    fun push(modal: PhoneModal) {
        modals.add(modal)
    }

    fun pop() {
        if (modals.isNotEmpty()) modals.removeAt(modals.lastIndex)
    }

    fun closeAll() {
        modals.clear()
    }

    fun top(): PhoneModal? = modals.lastOrNull()

    fun toast(text: String) {
        toastMessage = ToastMessage(++toastId, text)
    }

    fun dismissToast(id: Int) {
        if (toastMessage?.id == id) toastMessage = null
    }

    fun lines(): List<PhoneLine> {
        val result = mutableListOf<PhoneLine>()
        officialLines.forEach { line ->
            result += line.copy(ok = officialLoggedIn)
        }
        servers.forEach { server ->
            result += PhoneLine(
                id = "srv-${server.id}",
                name = server.name,
                sub = hostOf(server.url) + if (server.relay) " · 打洞 + 中继" else " · 打洞",
                base = server.base,
                src = SourceKind.Server,
                srcKey = "server:${server.id}",
                ok = server.loggedIn && server.online,
                offline = !server.online,
                server = server,
            )
        }
        tsLines.forEach { line -> result += line.copy(ok = tsLoggedIn) }
        return result
    }

    fun line(id: String): PhoneLine? = lines().firstOrNull { it.id == id }

    fun autoLine(): PhoneLine? = lines().filter { it.ok && it.base != null }.minByOrNull { it.base ?: Int.MAX_VALUE }

    fun isAuto(): Boolean {
        if (routeMode != "manual") return true
        val current = line(routeId ?: return true) ?: return true
        return !current.ok
    }

    fun currentLine(): PhoneLine? = if (isAuto()) autoLine() else line(routeId ?: "")

    fun identities(): List<PhoneIdentity> {
        val result = mutableListOf<PhoneIdentity>()
        if (officialLoggedIn) result += PhoneIdentity("official", SourceKind.Official, "官方服务器", officialAccount)
        servers.filter { it.loggedIn }.forEach { server ->
            result += PhoneIdentity("server:${server.id}", SourceKind.Server, "自有服务器", server.name, hostOf(server.url))
        }
        if (tsLoggedIn) result += PhoneIdentity("ts", SourceKind.Tailscale, "Tailscale", tsName, tsTailnet)
        return result
    }

    fun shownIdentity(): PhoneIdentity? {
        val all = identities()
        if (display != "auto" && all.any { it.key == display }) return all.first { it.key == display }
        return all.firstOrNull()
    }

    fun srcOk(key: String): Boolean = when {
        key == "official" -> officialLoggedIn
        key == "ts" -> tsLoggedIn
        else -> servers.any { "server:${it.id}" == key && it.loggedIn }
    }

    fun visibleDevices(): List<PhoneDevice> = devices.filter { device -> device.via.any { srcOk(it) } }

    fun matchFilter(device: PhoneDevice): Boolean {
        if (filter == "all") return true
        return device.via.any { key ->
            srcOk(key) && (key == filter || (filter == "server" && key.startsWith("server:")))
        }
    }

    fun accountName(key: String): String = when {
        key == "official" -> officialAccount
        key == "ts" -> tsName
        else -> servers.firstOrNull { "server:${it.id}" == key }?.name ?: ""
    }

    fun hostOf(url: String): String = url.replace(Regex("^https?://"), "").replace(Regex("/.*$"), "")

    fun latOf(line: PhoneLine?): Int? {
        if (line == null || !line.ok || line.base == null) return null
        return latencies[line.id] ?: line.base
    }

    fun level(ms: Int?): String = when {
        ms == null -> "off"
        ms <= 60 -> "good"
        ms <= 120 -> "fair"
        else -> "poor"
    }

    fun levelText(level: String): String = when (level) {
        "good" -> "流畅"
        "fair" -> "一般"
        "poor" -> "较差"
        else -> "超时"
    }

    fun lineMeta(line: PhoneLine): String = when (line.src) {
        SourceKind.Official -> line.sub.split(" · ")[0] + " · 打洞直连 · 端到端加密"
        SourceKind.Server -> (if (line.server?.relay == true) "打洞优先，失败走中继" else "仅打洞") + " · 端到端加密"
        else -> (if (line.id == "ts-direct") "WireGuard 点对点" else "DERP 中转") + " · 端到端加密"
    }

    fun sampleLatency() {
        lines().forEach { line ->
            val base = line.base ?: return@forEach
            val value = (base * (0.86 + Random.nextDouble() * 0.28)).toInt().coerceAtLeast(3)
            latencies[line.id] = value
            val history = (histories[line.id] ?: emptyList()) + value
            histories[line.id] = history.takeLast(24)
        }
    }

    fun remeasure() {
        if (measuring) return
        measuring = true
        scope.launch {
            delay(1300)
            sampleLatency()
            measuring = false
            toast("测速完成")
        }
    }

    fun updateServer(id: String, change: (PhoneServer) -> PhoneServer) {
        val index = servers.indexOfFirst { it.id == id }
        if (index >= 0) servers[index] = change(servers[index])
    }

    fun logoutOfficial() {
        officialLoggedIn = false
    }

    fun logoutTailscale() {
        tsLoggedIn = false
    }

    fun logoutAll() {
        officialLoggedIn = false
        tsLoggedIn = false
        servers.indices.forEach { index -> servers[index] = servers[index].copy(loggedIn = false) }
    }

    fun hostHome(): String? {
        if (officialLoggedIn) return "官方服务器"
        return servers.firstOrNull { it.loggedIn }?.name
    }

    fun addRecent(entry: RecentEntry) {
        val keep = recent.filterNot {
            if (entry.deviceId != null) it.deviceId == entry.deviceId else it.partnerId == entry.partnerId
        }
        recent.clear()
        recent.addAll(listOf(entry) + keep.take(7))
    }

    fun findPartner(id: String): PhonePartner {
        val norm = normalizeId(id)
        return partners.firstOrNull { normalizeId(it.id) == norm }
            ?: PhonePartner(formatId(id), "未知", PartnerHome.Official, "")
    }

    fun normalizeId(id: String): String = id.replace(Regex("\\s"), "")

    fun formatId(id: String): String = normalizeId(id).replace(Regex("(\\d{3})(?=\\d)"), "$1 ")

    fun fpGroups(fp: String): List<String> =
        fp.replace(Regex("[^0-9A-Fa-f]"), "").uppercase().chunked(4).filter { it.isNotEmpty() }

    fun addServer(name: String, url: String, fp: String, login: Boolean): PhoneServer {
        val server = PhoneServer(
            id = "u${serverSeq++}", name = name, url = url, fp = fpGroups(fp).joinToString(""),
            loggedIn = login, online = true, relay = true, fed = false, base = 22 + Random.nextInt(30),
        )
        servers += server
        return server
    }

    fun removeServer(id: String) {
        servers.removeAll { it.id == id }
    }

    fun routeForLine(line: PhoneLine): ConnectPath = when (line.src) {
        SourceKind.Official -> ConnectPath(
            line.name, "官方服务器", line.src,
            listOf("官方服务器寻址", "打洞判定", "握手与端到端加密", ""), false, "",
        )
        SourceKind.Server -> ConnectPath(
            line.name, "自有服务器", line.src,
            listOf("服务器寻址", "打洞（打不通自动走中继）", "握手与端到端加密", ""), true, "打洞失败，已改走中继",
        )
        else -> ConnectPath(
            line.name, "Tailscale", line.src,
            listOf("Tailnet 寻址", "建立 WireGuard 隧道", "握手与端到端加密", ""), false, "",
        )
    }

    fun startConnect(
        targetName: String,
        deviceId: String?,
        partnerId: String? = null,
        mode: DeviceMode,
        line: PhoneLine? = null,
        path: ConnectPath? = null,
        natHard: Boolean = false,
    ) {
        val connectPath = path ?: line?.let { routeForLine(it) } ?: return
        val modal = PhoneModal.Connect(targetName, deviceId, partnerId, mode, connectPath, line?.id, natHard)
        push(modal)
        scope.launch {
            while (true) {
                delay(800)
                if (modals.lastOrNull() !== modal) return@launch
                if (modal.stage == 1 && natHard) {
                    if (!connectPath.relayable) {
                        modal.fail = true
                        return@launch
                    }
                    modal.relay = true
                }
                modal.stage += 1
                if (modal.stage >= 3) {
                    modal.done = true
                    addRecent(
                        RecentEntry(
                            name = targetName,
                            deviceId = deviceId,
                            partnerId = partnerId,
                            path = if (modal.relay) "${connectPath.name} 中转" else connectPath.name,
                            whenText = "刚刚",
                        ),
                    )
                    if (mode == DeviceMode.Control || mode == DeviceMode.View) {
                        delay(700)
                        if (modals.lastOrNull() !== modal) return@launch
                        closeAll()
                        session = PhoneSession(targetName, deviceId, connectPath.name, line?.id, modal.relay)
                    }
                    return@launch
                }
            }
        }
    }

    fun enterSession(modal: PhoneModal.Connect) {
        closeAll()
        session = PhoneSession(modal.targetName, modal.deviceId, modal.path.name, modal.lineId, modal.relay)
    }

    fun closeSession() {
        session = null
    }

    fun failSwitch(deviceId: String?, mode: DeviceMode) {
        closeAll()
        if (deviceId != null) push(PhoneModal.ConnectRoute(deviceId, mode, defaultPick(deviceId)))
        else push(PhoneModal.RoutePick())
    }

    fun defaultPick(deviceId: String): String? {
        val device = devices.firstOrNull { it.id == deviceId } ?: return null
        val current = if (isAuto()) null else currentLine()
        if (current != null && device.via.contains(current.srcKey)) return current.id
        return reachableLines(device).minByOrNull { it.base ?: Int.MAX_VALUE }?.id
    }

    fun reachableLines(device: PhoneDevice): List<PhoneLine> =
        lines().filter { it.ok && device.via.contains(it.srcKey) }

    fun boundKeys(device: PhoneDevice): List<String> {
        val order: (String) -> Int = { key -> when {
            key == "official" -> 0
            key == "ts" -> 2
            else -> 1
        } }
        return device.via.sortedBy(order)
    }

    fun startAssistLookup(id: String): PhoneModal.Assist {
        val modal = PhoneModal.Assist(id)
        push(modal)
        scope.launch {
            delay(700)
            if (modals.lastOrNull() === modal) modal.stage = "ready"
        }
        return modal
    }

    fun startTailscaleWait(modal: PhoneModal.LoginTs) {
        modal.waiting = true
        scope.launch {
            delay(1800)
            if (modals.lastOrNull() === modal) {
                tsLoggedIn = true
                pop()
                if (top() is PhoneModal.LoginPick) pop()
                toast("已接入 Tailnet · $tsTailnet")
            }
        }
    }

    fun refreshHostCode() {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        host.code = (1..6).map { alphabet.random() }.joinToString("")
        host.show = true
        toast("验证码已刷新")
    }

    fun openScan(kind: String = "server") {
        val modal = PhoneModal.Scan().apply { this.kind = kind }
        push(modal)
        scope.launch {
            delay(1600)
            if (modals.lastOrNull() === modal) modal.found = true
        }
    }
}
