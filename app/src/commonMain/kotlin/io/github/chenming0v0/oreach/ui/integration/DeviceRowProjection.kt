// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*

private fun sourceOrder(key: String) = when (key) { "official" -> 0; "ts" -> 2; else -> 1 }
private val labelOrder = compareBy<String> { sourceOrder(it) }.thenBy { it }
private val displayOrder = compareBy<UiDevice, String>(labelOrder) { it.sourceKey }.thenBy { it.key }
private val primaryOrder = compareBy<UiDevice> {
    when {
        it.local && it.online -> 0
        it.local -> 1
        it.online && it.accepting == true -> 2
        it.online && it.accepting == null -> 3
        it.online -> 4
        else -> 5
    }
}.then(displayOrder)

/** 名称和平台保持稳定。连接键、在线状态及权限一起取自选中的真实来源。 */
private fun List<UiDevice>.oneRow(): UiDevice {
    if (size == 1 && first().sourceKeys.size == 1) return first()
    val primary = minWith(primaryOrder)
    val display = minWith(displayOrder)
    return primary.copy(
        displayName = display.displayName,
        platform = display.platform,
        sourceKeys = flatMap { it.sourceKeys }.distinct().sortedWith(labelOrder),
        memberKeys = flatMapTo(linkedSetOf()) { it.memberKeys },
    )
}

/** 一个已确认的 Ornova 身份只能关联一个 TS 节点，歧义时按各自的真实键保留。 */
private fun TailscaleState.deviceIdsByNode(): Map<String, String> = peers
    .mapNotNull { peer -> verifiedDeviceId(peer)?.let { id -> peer.id to id } }
    .groupBy { it.second }.values.mapNotNull { it.singleOrNull() }.toMap()

/** 每次由当前身份快照重建。memberKeys 供展示定位，操作必须复核主记录的身份。 */
fun UiSnapshot.deviceRows(): List<UiDevice> {
    val idsByNode = tailscale.deviceIdsByNode()
    val selfKey = tailscale.selfId?.takeIf { tailscale.loggedIn && it.isNotBlank() }
        ?.let { SavedDevice(it, it, TAILSCALE_IDENTITY).trustKey }
    return projectDevices().groupBy { row ->
        when {
            row.local -> "local"
            row.device.profileId == TAILSCALE_IDENTITY -> idsByNode[row.device.id] ?: row.key
            row.device.id.isOrnovaDeviceId() -> row.device.id
            else -> row.key
        }
    }.values.map { members ->
        val row = members.oneRow()
        if (row.local && selfKey != null) row.copy(memberKeys = row.memberKeys + selfKey) else row
    }
}
