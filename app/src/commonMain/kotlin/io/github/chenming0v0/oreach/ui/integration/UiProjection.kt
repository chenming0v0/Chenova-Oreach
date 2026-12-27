// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlin.math.roundToInt

data class UiDevice(val key: String, val device: SavedDevice, val platform: String,
    val online: Boolean, val accepting: Boolean?, val sourceKey: String,
    val local: Boolean = false, val sourceKeys: List<String> = listOf(sourceKey))

data class UiLine(val route: ConnectionRoute, val sourceKey: String, val source: String,
    val milliseconds: Int?, val latencyLabel: String, val usable: Boolean, val expired: Boolean,
    val sample: LatencySample? = null)

fun UiSnapshot.sourceKey(profileId: String?): String = when {
    profileId == TAILSCALE_IDENTITY -> "ts"
    account.profiles.any { it.id == profileId && it.source == IdentitySource.Official } -> "official"
    profileId != null -> "server:$profileId"
    else -> "direct"
}

fun UiSnapshot.projectDevices(): List<UiDevice> = buildList {
    account.devices.forEach { device ->
        val saved = SavedDevice(device.id, device.name, device.profileId)
        val local = isLocalDevice(saved)
        add(UiDevice(saved.trustKey, saved, device.platform, (account.routeAllowed(device.profileId, nowMillis / 1000) && device.onlineAt(nowMillis / 1000)) || (local && tailscale.ready), device.acceptingSessions,
            sourceKey(device.profileId), local, if (local) (listOf(sourceKey(device.profileId)) + localSourceKeys()).distinct() else listOf(sourceKey(device.profileId))))
    }
    if (tailscale.loggedIn && none { it.local }) {
        val id = tailscale.selfId ?: connection.info?.deviceId
        if (id != null) {
            val saved = SavedDevice(id, tailscale.selfName ?: account.localDevice?.name ?: "本机", TAILSCALE_IDENTITY)
            add(UiDevice(saved.trustKey, saved, account.localDevice?.platform ?: "unknown", tailscale.ready,
                tailnetHost.listening && media.platform.hostAvailable, "ts", local = true, sourceKeys = localSourceKeys()))
        }
    }
    if (tailscale.loggedIn) tailscale.peers.filter { it.id != tailscale.selfId }.forEach { peer ->
        val saved = SavedDevice(peer.id, peer.name, TAILSCALE_IDENTITY)
        // TS快照未提供操作系统和共享许可，不根据名字猜测。
        add(UiDevice(saved.trustKey, saved, "unknown", tailscale.ready && peer.online, null, "ts"))
    }
}

fun UiSnapshot.projectLines(): List<UiLine> = connection.routes.routes.map { route ->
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

fun UiSnapshot.hostProfile(): ControlProfile? = account.controls.values.filter { it.usableAt(nowMillis / 1000) &&
    account.identities.any { identity -> identity.id == it.profileId && identity.validAt(nowMillis / 1000) } }
    .sortedWith(compareBy<ControlProfile> { it.source.ordinal }.thenByDescending { profile ->
        account.identities.firstOrNull { it.id == profile.profileId }?.lastLoginAt ?: 0
    }).firstOrNull()

fun UiSnapshot.assistanceProfiles() = orderedIdentities().filter { identity ->
    val control = account.controls[identity.id]
    identity.source != IdentitySource.Tailscale && control?.accountId == identity.accountId &&
        control.source == identity.source && control.usableAt(nowMillis / 1000)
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
