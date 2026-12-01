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
/** 原型按官方、自建、Tailnet展示；同一来源内部保持服务端顺序。 */
private fun UiSnapshot.displayDevices(): List<UiDevice> = projectDevices().sortedBy {
    when (it.sourceKey) { "official" -> 0; "ts" -> 2; else -> 1 }
}

fun UiSnapshot.phoneDevices(): List<PhoneDevice> = displayDevices().map {
    PhoneDevice(it.key, it.device.name, if (it.platform == "android") DeviceOs.Android else DeviceOs.Windows,
        it.online, noShare = !it.accepting, via = listOf(it.sourceKey), did = it.device.id,
        profileId = it.device.profileId, platform = it.platform)
}
fun UiSnapshot.desktopDevices(): List<DesktopDevice> = displayDevices().map {
    DesktopDevice(it.key, it.device.name, when (it.platform) { "windows" -> "win"; "android" -> "android"; else -> "unknown" },
        it.online, noShare = !it.accepting, via = listOf(it.sourceKey), did = it.device.id, profileId = it.device.profileId)
}
fun UiSnapshot.phoneLines(): List<PhoneLine> = projectLines().map {
    val kind = when (it.source) { "official" -> SourceKind.Official; "server" -> SourceKind.Server; "ts" -> SourceKind.Tailscale; else -> SourceKind.None }
    PhoneLine(it.route.id, it.route.name, "${it.route.path} · ${it.route.reason}", it.milliseconds, kind, it.sourceKey, it.usable,
        server = phoneServers().firstOrNull { server -> server.id == it.route.profileId },
        latencyLabel = it.latencyLabel, targetDeviceId = it.route.targetDeviceId)
}
fun UiSnapshot.desktopLines(): List<DesktopLine> = projectLines().map {
    DesktopLine(it.route.id, it.route.name, "${it.route.path} · ${it.route.reason}", it.milliseconds, it.source, it.sourceKey, it.usable,
        serverId = it.route.profileId, latencyLabel = it.latencyLabel, targetDeviceId = it.route.targetDeviceId)
}
fun UiSnapshot.phoneIdentities(): List<PhoneIdentity> = orderedIdentities().map {
    PhoneIdentity(it.id, when (it.source) { IdentitySource.Official -> SourceKind.Official; IdentitySource.SelfHosted -> SourceKind.Server; IdentitySource.Tailscale -> SourceKind.Tailscale },
        it.sourceName, it.username, it.sourceName)
}
fun UiSnapshot.desktopIdentities(): List<DesktopIdentity> = orderedIdentities().map {
    DesktopIdentity(it.id, when (it.source) { IdentitySource.Official -> "official"; IdentitySource.SelfHosted -> "server"; IdentitySource.Tailscale -> "ts" },
        it.sourceName, it.username, it.sourceName)
}
fun UiSnapshot.savedDevice(key: String): SavedDevice? = projectDevices().firstOrNull { it.key == key }?.device
    ?: library.devices.firstOrNull { it.trustKey == key }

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
