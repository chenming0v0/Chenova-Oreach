// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.phone.*
import io.github.chenming0v0.oreach.ui.desktop.*
import kotlin.math.roundToInt

fun UiSnapshot.phoneServers(): List<PhoneServer> = account.profiles.filter { it.source == IdentitySource.SelfHosted }.map { profile ->
    val server = account.servers[profile.id]
    PhoneServer(profile.id, profile.name, profile.url, profile.fingerprint,
        account.identities.any { it.id == profile.id && it.validAt(nowMillis / 1000) },
        account.controls[profile.id]?.usableAt(nowMillis / 1000) == true && server?.notice == null,
        server?.relaySupported == true, false,
        server?.latency?.takeIf { it.reachable && !it.stale(nowMillis) }?.milliseconds?.roundToInt())
}
fun UiSnapshot.desktopServers(): List<DesktopServer> = phoneServers().map {
    DesktopServer(it.id, it.name, it.url, it.fp, it.loggedIn, it.online, it.relay, it.fed, it.base)
}

internal fun defaultServerName(origin: String): String {
    val authority = origin.removePrefix("https://")
    val host = if (authority.startsWith('[')) authority.substringBefore(']') + "]" else authority.substringBefore(':')
    val name = if (host.startsWith('[') || host.all { it.isDigit() || it == '.' }) host
        else host.substringBefore('.').ifBlank { host }
    return name.take(80)
}

/** 排序和别名只影响列表。连接、管理和收藏始终按原始来源与设备 ID 解析。 */
private fun UiSnapshot.displayDevices(): List<UiDevice> = deviceRows().sortedBy {
    if (it.local) -1 else when (it.sourceKeys.firstOrNull()) { "official" -> 0; "ts" -> 2; else -> 1 }
}

fun UiSnapshot.phoneDevices(): List<PhoneDevice> = displayDevices().map {
    PhoneDevice(it.key, it.displayName, when (it.platform) {
        "android" -> DeviceOs.Android
        "windows" -> DeviceOs.Windows
        else -> DeviceOs.Unknown
    },
        it.online, via = it.sourceKeys, did = it.device.id,
        profileId = it.device.profileId, platform = it.platform, local = it.local, assistanceUnknown = false,
        accepting = it.accepting, memberKeys = it.memberKeys, ownerAccount = it.device.ownerAccount, ownerInstance = it.device.ownerInstance)
}
fun UiSnapshot.desktopDevices(): List<DesktopDevice> = displayDevices().map {
    DesktopDevice(it.key, it.displayName, when (it.platform) { "windows" -> "win"; "android" -> "android"; else -> "unknown" },
        it.online, via = it.sourceKeys, did = it.device.id, profileId = it.device.profileId,
        local = it.local, assistanceUnknown = false, accepting = it.accepting,
        memberKeys = it.memberKeys, ownerAccount = it.device.ownerAccount, ownerInstance = it.device.ownerInstance)
}
private fun ConnectionRoute.optionDescription(expired: Boolean): String {
    val transport = when {
        source != RouteSource.Tailscale -> when (path) {
            "tailcat" -> "临时 Tailscale"
            "direct-quic", "direct" -> "点对点直连"
            "relay-quic", "relay" -> "服务器中转"
            else -> "连接路径待确认"
        }
        path.contains("derp", ignoreCase = true) -> "DERP 中转 · WireGuard 加密"
        path.equals("direct", ignoreCase = true) -> "点对点直连 · WireGuard 加密"
        else -> "WireGuard 加密 · 连接路径待确认"
    }
    val detail = sourceUnavailableReason ?: reason
    return if (expired || detail.isBlank()) transport else "$transport · $detail"
}

fun UiSnapshot.phoneLines(): List<PhoneLine> = projectLines().map {
    val kind = when (it.source) { "official" -> SourceKind.Official; "server" -> SourceKind.Server; "ts" -> SourceKind.Tailscale; else -> SourceKind.None }
    val name = if (it.route.source == RouteSource.Tailscale) tailscaleDisplayName(it.route.name) else it.route.name
    PhoneLine(it.route.id, name, it.route.optionDescription(it.expired), it.milliseconds, kind, it.sourceKey, it.usable,
        server = phoneServers().firstOrNull { server -> server.id == it.route.profileId },
        latencyLabel = it.latencyLabel, targetDeviceId = it.route.targetDeviceId)
}
fun UiSnapshot.desktopLines(): List<DesktopLine> = projectLines().map {
    val name = if (it.route.source == RouteSource.Tailscale) tailscaleDisplayName(it.route.name) else it.route.name
    DesktopLine(it.route.id, name, it.route.optionDescription(it.expired), it.milliseconds, it.source, it.sourceKey, it.usable,
        serverId = it.route.profileId, latencyLabel = it.latencyLabel, targetDeviceId = it.route.targetDeviceId)
}
private fun UiSnapshot.displayIdentities(): List<LoginIdentity> = account.identities.filter { it.rememberedAt(nowMillis / 1000) }.sortedWith(
    compareBy<LoginIdentity> { it.source.ordinal }.thenBy { identity ->
        account.profiles.indexOfFirst { it.id == identity.id }.takeIf { it >= 0 } ?: Int.MAX_VALUE
    },
)

private fun UiSnapshot.identityHost(identity: LoginIdentity): String? =
    account.profiles.firstOrNull { it.id == identity.id && it.source == IdentitySource.SelfHosted }
        ?.url?.substringAfter("://")?.substringBefore('/')

fun UiSnapshot.phoneIdentities(): List<PhoneIdentity> = displayIdentities().map { identity ->
    when (identity.source) {
        IdentitySource.Official -> PhoneIdentity(identity.id, SourceKind.Official, "官方服务器", identity.username)
        IdentitySource.SelfHosted -> PhoneIdentity(identity.id, SourceKind.Server, "自有服务器", identity.sourceName, identityHost(identity))
        IdentitySource.Tailscale -> PhoneIdentity(identity.id, SourceKind.Tailscale, "Tailscale", identity.username)
    }
}
fun UiSnapshot.desktopIdentities(): List<DesktopIdentity> = displayIdentities().map { identity ->
    when (identity.source) {
        IdentitySource.Official -> DesktopIdentity(identity.id, "official", "官方服务器", identity.username)
        IdentitySource.SelfHosted -> DesktopIdentity(identity.id, "server", "自有服务器", identity.sourceName, identityHost(identity))
        IdentitySource.Tailscale -> DesktopIdentity(identity.id, "ts", "Tailscale", identity.username)
    }
}
fun UiSnapshot.savedDevice(key: String): SavedDevice? = projectDevices().firstOrNull { it.key == key }?.device
    ?: library.devices.firstOrNull { it.trustKey == key && matchesPartnerOwner(it) }

internal fun UiSnapshot.tailnetAddress(deviceId: String, profileId: String?): String? {
    val device = SavedDevice(deviceId, deviceId, profileId)
    if (isLocalDevice(device)) return tailscale.addresses.firstOrNull()
    val row = deviceRows().singleOrNull { device.trustKey in it.memberKeys && !it.local } ?: return null
    val peer = tailscale.peers.singleOrNull {
        SavedDevice(it.id, it.name, TAILSCALE_IDENTITY).trustKey in row.memberKeys
    } ?: return null
    return peer.targetIp?.takeIf { it in peer.addresses } ?: peer.addresses.firstOrNull()
}

internal fun UiSnapshot.isOwnedDevice(device: SavedDevice): Boolean {
    if (isLocalDevice(device) || device.profileId == TAILSCALE_IDENTITY) return true
    // 裸编号跨来源拦截，已明确绑定的伙伴按服务实例区分同号设备。
    val target = device.ownerInstance ?: account.controls[device.profileId]?.instanceId
    return account.devices.any {
        val origin = account.controls[it.profileId]?.instanceId
        it.id == device.id || (it.assistId == device.id && (target == null || origin == null || target == origin))
    }
}

internal fun UiSnapshot.partnerFavorites() = library.devices.filter { it.favorite && matchesPartnerOwner(it) && !isOwnedDevice(it) }
    .map { if (it.name == it.id) it.copy(name = "伙伴设备") else it }

internal class FavoriteCodes {
    private val codes = mutableMapOf<String, String>()

    fun retain(snapshot: UiSnapshot) {
        val visible = snapshot.partnerFavorites().map { it.trustKey }.toSet()
        codes.keys.retainAll(visible)
    }

    fun read(device: SavedDevice) = codes[device.trustKey].orEmpty()

    fun save(device: SavedDevice, code: String) {
        if (code.isEmpty()) codes.remove(device.trustKey) else codes[device.trustKey] = code
    }

    fun clear() = codes.clear()
}

internal fun UiSnapshot.recentDevices(): List<SavedDevice> = library.devices.filter {
    it.lastConnectedAt != null && matchesPartnerOwner(it) && !isOwnedDevice(it)
}
    .sortedByDescending { it.lastConnectedAt }.distinctBy { it.trustKey }.take(8)

internal fun UiSnapshot.recentTime(at: Long): String {
    val minutes = ((nowMillis - at) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "$minutes 分钟前"
        minutes < 1440 -> "${minutes / 60} 小时前"
        else -> "${minutes / 1440} 天前"
    }
}

fun UiResult.message(): String = when (this) {
    is UiResult.Accepted -> message
    is UiResult.Completed -> message
    is UiResult.Unavailable -> reason
}

/** 保留原型四步布局；状态只由实际连接/媒体事件推进。 */
fun UiSnapshot.connectionStage(): Int = when {
    streaming -> 3
    media.authorization != null -> 2
    connection.phase == LinkPhase.Connecting -> 1
    else -> 0
}
fun UiSnapshot.connectionFailure(): Boolean = connection.notice != null || media.notice != null || connection.phase == LinkPhase.Failed

// 信任校验继续使用公钥身份，协助历史只显示可再次输入的公开编号。
internal fun SavedDevice.partnerRecord(): SavedDevice =
    if (assistId == null) this else copy(id = assistId, name = "伙伴设备", assistId = null)
