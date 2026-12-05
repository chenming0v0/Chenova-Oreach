// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.ConnectionState
import io.github.chenming0v0.oreach.domain.MediaAuthorizationSource
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.RouteSource

internal fun ConnectionState.selectedConnectionPathHint(routeId: String): String? {
    val route = routes.routes.firstOrNull { it.id == routeId } ?: return null
    return when (route.source) {
        RouteSource.SelfHosted -> when (route.path) {
            "relay", "relay-quic" -> "已选服务器中继"
            else -> null
        }
        RouteSource.Tailscale -> when (route.path) {
            "derp" -> "最近探测经 DERP"
            "peer_relay" -> "最近探测经 Tailnet 对等中继"
            else -> null
        }
        else -> null
    }
}

internal fun ConnectionState.confirmedConnectionPathHint(routeId: String?): String? {
    val authorization = mediaAuthorization ?: return null
    if (authorization.role != MediaRole.Client || authorization.routeId != routeId || activeRouteId != routeId) return null
    // Tailnet 候选路径来自探测，媒体授权未携带会话实际走的传输路径。
    if (authorization.source != MediaAuthorizationSource.ControlPlane) return null
    return when (activePath) {
        "relay", "relay-quic" -> "已确认服务器中继"
        "tailcat" -> "已通过临时 Tailscale 连接"
        "direct", "direct-quic" -> "已确认点对点直连"
        else -> null
    }
}
