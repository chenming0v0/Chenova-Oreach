// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlin.math.roundToInt

data class UiDevice(val key: String, val device: SavedDevice, val platform: String,
    val online: Boolean, val accepting: Boolean, val sourceKey: String)

data class UiLine(val route: ConnectionRoute, val sourceKey: String, val source: String,
    val milliseconds: Int?, val latencyLabel: String, val usable: Boolean)

fun UiSnapshot.sourceKey(profileId: String?): String = when {
    profileId == TAILSCALE_IDENTITY -> "ts"
    account.profiles.any { it.id == profileId && it.source == IdentitySource.Official } -> "official"
    profileId != null -> "server:$profileId"
    else -> "direct"
}

fun UiSnapshot.projectDevices(): List<UiDevice> = buildList {
    account.devices.forEach { device ->
        val saved = SavedDevice(device.id, device.name, device.profileId)
        add(UiDevice(saved.trustKey, saved, device.platform, device.onlineAt(nowMillis / 1000), device.acceptingSessions,
            sourceKey(device.profileId)))
    }
    if (tailscale.loggedIn) tailscale.peers.forEach { peer ->
        val saved = SavedDevice(peer.id, peer.name, TAILSCALE_IDENTITY)
        // TS快照未提供操作系统和共享许可，不根据名字猜测。
        add(UiDevice(saved.trustKey, saved, "unknown", peer.online, true, "ts"))
    }
}

fun UiSnapshot.projectLines(): List<UiLine> = connection.routes.routes.map { route ->
    val samples = listOfNotNull(route.latency, account.servers[route.profileId]?.latency,
        connection.latency?.takeIf { it.routeId == route.id && it.sessionId == connection.sessionId },
        if (route.source == RouteSource.Tailscale) tailscale.peers.firstOrNull { it.id == connection.routeTarget }?.latency else null)
    val sample = samples.filter { it.target != LatencyTarget.Device || it.targetId == connection.routeTarget }.maxByOrNull { it.measuredAt }
    val fresh = sample?.takeIf { it.reachable && !it.stale(nowMillis) }
    UiLine(route, if (route.source == RouteSource.Tailscale) "ts" else sourceKey(route.profileId),
        when (route.source) { RouteSource.Official -> "official"; RouteSource.SelfHosted -> "server"; RouteSource.Tailscale -> "ts"; RouteSource.Direct -> "direct" },
        fresh?.milliseconds?.roundToInt(),
        if (sample == null) "待测速" else "${sample.target.label} · ${sample.label(nowMillis)}",
        route.usableAt(nowMillis) && route.targetDeviceId != null && route.targetDeviceId == connection.routeTarget && route.grant == SessionPurpose.RemoteControl.wire)
}

fun UiSnapshot.orderedIdentities(): List<LoginIdentity> = account.identities.filter { it.validAt(nowMillis / 1000) }
    .sortedWith(compareBy<LoginIdentity> { it.source.ordinal }.thenByDescending { it.lastLoginAt })

fun UiSnapshot.hostProfile(): ControlProfile? = account.controls.values.filter { it.usableAt(nowMillis / 1000) &&
    account.identities.any { identity -> identity.id == it.profileId && identity.validAt(nowMillis / 1000) } }
    .sortedWith(compareBy<ControlProfile> { it.source.ordinal }.thenByDescending { profile ->
        account.identities.firstOrNull { it.id == profile.profileId }?.lastLoginAt ?: 0
    }).firstOrNull()
