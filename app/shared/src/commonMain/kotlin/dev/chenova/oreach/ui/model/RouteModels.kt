// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.model

/** 连接线路类型。 */
enum class RouteKind { PUBLIC, SELF_HOSTED, TAILSCALE, LAN }

/**
 * 一条可选连接线路；延迟未知时为 null（UI 显示“--”）。
 */
data class RouteOption(
    val id: String,
    val kind: RouteKind,
    val name: String,
    val subtitle: String,
    val latencyMs: Int?,
    /** 延迟探测目标（URL 或 host:port）；null 表示暂不可测。 */
    val endpoint: String? = null,
    val available: Boolean = true,
    val selected: Boolean = false,
)

/** 线路分组（公益 / 自建 / Tailscale / 局域网）。 */
data class RouteGroup(
    val title: String,
    val routes: List<RouteOption>,
)

/** 把线路按类型分组，空组自动省略。 */
fun groupRoutes(routes: List<RouteOption>): List<RouteGroup> = listOf(
    RouteGroup("公益线路", routes.filter { it.kind == RouteKind.PUBLIC }),
    RouteGroup("自建线路", routes.filter { it.kind == RouteKind.SELF_HOSTED }),
    RouteGroup("Tailscale", routes.filter { it.kind == RouteKind.TAILSCALE }),
    RouteGroup("局域网直连", routes.filter { it.kind == RouteKind.LAN }),
).filter { it.routes.isNotEmpty() }
