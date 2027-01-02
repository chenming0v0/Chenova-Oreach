// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlin.math.roundToInt

data class UiDevice(val key: String, val device: SavedDevice, val platform: String,
    val online: Boolean, val accepting: Boolean?, val sourceKey: String,
    val local: Boolean = false, val sourceKeys: List<String> = listOf(sourceKey),
    val displayName: String = device.name, val memberKeys: Set<String> = setOf(key),
    val searchAliases: List<String> = emptyList())

data class UiLine(val route: ConnectionRoute, val sourceKey: String, val source: String,
    val milliseconds: Int?, val latencyLabel: String, val usable: Boolean, val expired: Boolean,
    val sample: LatencySample? = null)

fun UiSnapshot.sourceKey(profileId: String?): String = when {
    profileId == TAILSCALE_IDENTITY -> "ts"
    account.profiles.any { it.id == profileId && it.source == IdentitySource.Official } -> "official"
    profileId != null -> "server:$profileId"
    else -> "direct"
}

internal fun normalizeTailscalePlatform(rawOs: String, hostname: String): String =
    when (rawOs.trim().lowercase()) {
        "windows" -> "windows"
        "android" -> "android"
        "darwin", "macos" -> "macos"
        "linux" -> "linux"
        "ios" -> "ios"
        else -> {
            val cleanHost = hostname.trim().removeSuffix(".").lowercase()
            if (cleanHost == "oreach-windows" || cleanHost.startsWith("oreach-windows-")) "windows" else "unknown"
        }
    }

private val tailscaleMagicDnsSuffix = ".ts.net"
private val tailscaleMofoSuffix = Regex("""(?i)-mofo(?:-\d+)?$""")

internal fun tailscaleDisplayName(name: String): String {
    val trimmed = name.trim().removeSuffix(".")
    val withoutSuffix = if (trimmed.endsWith(tailscaleMagicDnsSuffix, ignoreCase = true)) {
        val tailnet = trimmed.dropLast(tailscaleMagicDnsSuffix.length)
        tailnet.substringBeforeLast('.', tailnet)
    } else trimmed
    var clean = withoutSuffix
    while (tailscaleMofoSuffix.containsMatchIn(clean)) {
        clean = clean.replace(tailscaleMofoSuffix, "")
    }
    while (clean.startsWith("oreach-", ignoreCase = true)) {
        clean = clean.drop("oreach-".length)
    }
    return clean.trim().trimEnd('-').ifBlank { "未命名设备" }
}

/** 每个来源保留独立的真实身份、所有者和状态。界面列表使用 deviceRows()。 */
fun UiSnapshot.projectDevices(): List<UiDevice> = buildList {
    val now = nowMillis / 1000
    account.devices.forEach { device ->
        val identity = account.identities.firstOrNull { it.id == device.profileId && it.rememberedAt(now) } ?: return@forEach
        val control = matchingControl(identity)
        val saved = SavedDevice(device.id, device.name, device.profileId,
            ownerAccount = identity.accountId, ownerInstance = control?.instanceId)
        val local = isLocalDevice(saved)
        // 首次列表可能早于首个心跳。只有本来源、本账号、本机的有效租约能补充在线状态。
        val localLease = local && control != null && control.deviceId == device.id &&
            control.usableAt(now) && control.leaseExpiresAt > now
        val online = (account.routeAllowed(device.profileId, now) && (device.onlineAt(now) || localLease)) ||
            (local && tailscale.ready)
        val accepting = !local && online && device.acceptingSessions && control?.usableAt(now) == true
        val source = sourceKey(device.profileId)
        add(UiDevice(saved.trustKey, saved, device.platform, online, accepting, source, local,
            if (local) (listOf(source) + localSourceKeys()).distinct() else listOf(source)))
    }
    if (tailscale.loggedIn && none { it.local }) {
        val id = tailscale.selfId
        if (id != null) {
            val localName = tailscale.selfName?.let(::tailscaleDisplayName)?.takeIf { it.isNotBlank() }
                ?: account.localDevice?.name ?: "本机"
            val saved = SavedDevice(id, localName, TAILSCALE_IDENTITY)
            add(UiDevice(saved.trustKey, saved,
                account.localDevice?.platform ?: normalizeTailscalePlatform("", tailscale.selfName.orEmpty()),
                tailscale.ready, false, "ts", local = true, sourceKeys = localSourceKeys(),
                searchAliases = listOfNotNull(tailscale.selfName)))
        }
    }
    if (tailscale.loggedIn) {
        val activeSessionPeers = setOfNotNull(
            connection.peerDeviceId,
            connection.selectedDevice?.id,
            connection.tailnetSession?.peerId,
            media.authorization?.peerDeviceId,
            pendingConnection?.device?.id,
        )
        tailscale.peers.groupBy { it.id }.values.forEach { matches ->
            // 与引擎一致，排除身份不唯一或回指本机的节点。TS 节点 ID 与账号设备 ID 属于不同命名空间。
            val peer = matches.singleOrNull() ?: return@forEach
            val saved = SavedDevice(peer.id, tailscaleDisplayName(peer.name), TAILSCALE_IDENTITY)
            if (isLocalDevice(saved)) return@forEach
            // 隐藏未绑定且离线的 TS 幽灵节点；在线未绑定节点和已绑定离线节点继续保留。
            if (!peer.online && tailscale.verifiedDeviceId(peer) == null && peer.id !in activeSessionPeers) return@forEach
            val accepting = peer.sameAccount == true && tailscale.hasNodeIdentity(peer)
            add(UiDevice(saved.trustKey, saved, normalizeTailscalePlatform(peer.os, peer.name),
                tailscale.ready && peer.online, accepting, "ts",
                searchAliases = listOf(peer.name)))
        }
    }
}

fun UiSnapshot.projectLines(): List<UiLine> = connection.routes.routes.map { candidate ->
    // 本机身份可能晚于查线结果返回，旧线路不可再标作可选。
    val target = candidate.targetDeviceId
    val profileId = if (candidate.source == RouteSource.Tailscale) TAILSCALE_IDENTITY else candidate.profileId
    val route = if (candidate.grant == SessionPurpose.RemoteControl.wire && target != null &&
        isLocalDevice(SavedDevice(target, target, profileId))) candidate.copy(sourceUnavailableReason = "本机不可远控") else candidate
    val expired = route.targetDeviceId != null && route.expiresAt?.let { it <= nowMillis } == true
    val unavailableLabel = when {
        route.targetDeviceId == null -> null
        expired -> "已过期"
        route.sourceUnavailableReason != null -> route.sourceUnavailableReason
        route.available -> null
        route.unavailableCode == "timeout" -> "超时"
        route.unavailableCode == "device_offline" -> "离线"
        else -> "不可用"
    }
    val samples = listOfNotNull(route.latency, account.servers[route.profileId]?.latency,
        connection.latency?.takeIf { it.routeId == route.id && it.sessionId == connection.sessionId },
        if (route.source == RouteSource.Tailscale) tailscale.peers.firstOrNull { it.id == connection.routeTarget }?.latency else null)
    val sample = samples.filter { it.target != LatencyTarget.Device || it.targetId == connection.routeTarget }.maxByOrNull { it.measuredAt }
    val fresh = sample?.takeIf { unavailableLabel == null && it.reachable && !it.stale(nowMillis) }
    val key = if (route.source == RouteSource.Tailscale) "ts" else sourceKey(route.profileId)
    UiLine(route, key,
        when { route.source == RouteSource.Direct -> "direct"; key == "official" -> "official"; key == "ts" -> "ts"; else -> "server" },
        fresh?.milliseconds?.roundToInt(),
        unavailableLabel ?: if (sample == null) "待测速" else "${sample.target.label} · ${sample.label(nowMillis)}",
        route.source != RouteSource.Direct && route.usableAt(nowMillis) && route.targetDeviceId != null &&
            route.targetDeviceId == connection.routeTarget && route.grant == SessionPurpose.RemoteControl.wire,
        expired = expired, sample = fresh)
}

internal fun UiSnapshot.fastestCandidate(ids: Collection<String>): String? {
    val choices = projectLines().filter { it.usable && it.route.id in ids }
    if (choices.size < 2 || choices.any { it.milliseconds == null }) return null
    val scope = choices.first().sample?.let { it.target to it.targetId } ?: return null
    if (choices.any { it.sample?.let { sample -> sample.target to sample.targetId } != scope }) return null
    return choices.minByOrNull { it.sample?.milliseconds ?: Double.MAX_VALUE }?.route?.id
}

internal fun UiSnapshot.routeSummaryFor(routeId: String, source: String): String {
    val path = connection.routes.routes.firstOrNull { it.id == routeId && it.usableAt(nowMillis) }
        ?.path?.lowercase() ?: return "连接路径待确认"
    return when {
        source == "ts" -> when (path) {
            "direct" -> "WireGuard 点对点 · 端到端加密"
            "derp" -> "DERP 中转 · WireGuard 加密"
            "peer_relay" -> "Tailnet 节点中转 · WireGuard 加密"
            else -> "WireGuard 加密 · 路径待确认"
        }
        path == "tailcat" -> "临时 Tailscale · 端到端加密"
        path == "relay-quic" || path == "relay" -> "中继 · 端到端加密"
        path == "direct-quic" || path == "direct" -> "打洞直连 · 端到端加密"
        else -> "连接路径待确认"
    }
}

internal fun ConnectionState.recentRouteName(): String? {
    val path = activePath.orEmpty()
    val relay = path.contains("relay", ignoreCase = true) || path.contains("derp", ignoreCase = true)
    val name = activeRouteName?.takeIf { it.isNotBlank() }
    return when {
        relay -> name?.let { if ("中继" in it) it else "$it · 中继" } ?: "中继"
        else -> name
    }
}

internal fun AccountState.needsPinReview(profile: ServerProfile, submitError: String?): Boolean =
    profile.pinned && (servers[profile.id]?.notice?.code == "identity_changed" ||
        controls[profile.id]?.notice?.code == "identity_changed" ||
        notice?.let { it.code in setOf("identity_changed", "fingerprint") && it.message == submitError } == true)

internal fun defaultRouteEmptyReason(signedIn: Boolean): String = if (signedIn) {
    "连接设备前，可在设备页查询并选择线路"
} else {
    "登录官方账号、添加自己的服务器或登录 Tailscale 后即可选择"
}

internal fun UiSnapshot.serverProbeReadings(): List<Pair<String, String>> = account.profiles.mapNotNull { profile ->
    val sample = account.servers[profile.id]?.latency?.takeIf { it.target == LatencyTarget.Server } ?: return@mapNotNull null
    val name = if (profile.source == IdentitySource.Official) "官方服务器" else profile.name
    name to sample.label(nowMillis)
}

fun UiSnapshot.orderedIdentities(): List<LoginIdentity> = account.identities.filter { it.validAt(nowMillis / 1000) }
    .sortedWith(compareBy<LoginIdentity> { it.source.ordinal }.thenByDescending { it.lastLoginAt })

private fun UiSnapshot.matchingControl(identity: LoginIdentity): ControlProfile? =
    account.controls[identity.id]?.takeIf { control ->
        identity.source != IdentitySource.Tailscale && identity.id !in account.pausedProfileIds &&
            control.profileId == identity.id && control.source == identity.source && control.accountId == identity.accountId
    }

fun UiSnapshot.hostProfile(): ControlProfile? = assistanceProfiles().firstOrNull()?.let { account.controls[it.id] }

fun UiSnapshot.assistanceProfiles() = orderedIdentities().filter { identity ->
    matchingControl(identity)?.usableAt(nowMillis / 1000) == true
}

internal data class AssistRouteOption(val id: String?, val label: String) {
    val key get() = id ?: "direct"
    val description get() = when (id) {
        null -> "伙伴所在服务器"
        "tailscale" -> "临时组网"
        else -> "自建中转"
    }
}

internal fun UiSnapshot.assistRoutes(main: String): List<AssistRouteOption> = buildList {
    for (identity in orderedIdentities().filter { it.source == IdentitySource.SelfHosted && it.id != main }) {
        if (account.controls[identity.id]?.usableAt(nowMillis / 1000) == true) add(AssistRouteOption(identity.id, identity.sourceName))
    }
    add(AssistRouteOption(null, "主服务直连"))
    if (account.controls[main]?.source == IdentitySource.SelfHosted) add(AssistRouteOption(main, "当前自建服务器"))
    add(AssistRouteOption("tailscale", "临时 Tailscale"))
}
