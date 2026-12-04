// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.host

/** 本机被控授权状态；最终页面由媒体管理器状态驱动。 */
data class HostPermissionState(
    val peerName: String,
    val displayName: String,
    val phase: Phase = Phase.AwaitingConsent,
    val allowInput: Boolean = false,
    val audioEnabled: Boolean = false,
    val failure: String? = null,
) {
    enum class Phase { AwaitingConsent, Preparing, Ready, Pairing, Active, Stopping, Closed, Failed }
    val canAccept: Boolean get() = phase == Phase.AwaitingConsent
    val canStop: Boolean get() = phase in setOf(Phase.Preparing, Phase.Ready, Phase.Pairing, Phase.Active, Phase.Failed)
}
