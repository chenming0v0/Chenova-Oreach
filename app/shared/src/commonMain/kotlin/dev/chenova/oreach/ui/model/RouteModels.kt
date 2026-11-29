// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.model

/** 连接线路类型。 */
enum class RouteKind { PUBLIC, SELF_HOSTED, TAILSCALE, LAN }

/**
 * 一条可选连接线路。
 *
 * v0 的延迟来自本地演示数据；M2 由引擎探测后通过 EngineBridge 返回真实值。
 */
data class RouteOption(
    val id: String,
    val kind: RouteKind,
    val name: String,
    val subtitle: String,
    val latencyMs: Int?,
    val available: Boolean = true,
    val selected: Boolean = false,
)

/** 线路分组（公益 / 自建 / Tailscale / 局域网）。 */
data class RouteGroup(
    val title: String,
    val routes: List<RouteOption>,
)

/** v0 演示线路：接入引擎探测前保证 UI 可交互。 */
fun demoRoutes(): List<RouteOption> = listOf(
    RouteOption(
        id = "public-auto",
        kind = RouteKind.PUBLIC,
        name = "MoFo 公益 · 自动",
        subtitle = "公益后端 · 按延迟优选",
        latencyMs = 12,
        selected = true,
    ),
    RouteOption(
        id = "self-home",
        kind = RouteKind.SELF_HOSTED,
        name = "老辰的家",
        subtitle = "https://home.chenlin.dev",
        latencyMs = 48,
    ),
    RouteOption(
        id = "self-studio",
        kind = RouteKind.SELF_HOSTED,
        name = "工作室节点",
        subtitle = "https://ts.chenova.dev",
        latencyMs = null,
        available = false,
    ),
    RouteOption(
        id = "tailnet-laptop",
        kind = RouteKind.TAILSCALE,
        name = "老辰的笔记本 · Tailnet",
        subtitle = "100.101.102.103",
        latencyMs = 24,
    ),
    RouteOption(
        id = "lan-living",
        kind = RouteKind.LAN,
        name = "客厅台式机 · 局域网",
        subtitle = "192.168.1.23:47833",
        latencyMs = 6,
    ),
)

/** 把线路按类型分组，空组自动省略。 */
fun groupRoutes(routes: List<RouteOption>): List<RouteGroup> = listOf(
    RouteGroup("公益线路", routes.filter { it.kind == RouteKind.PUBLIC }),
    RouteGroup("自建线路", routes.filter { it.kind == RouteKind.SELF_HOSTED }),
    RouteGroup("Tailscale", routes.filter { it.kind == RouteKind.TAILSCALE }),
    RouteGroup("局域网直连", routes.filter { it.kind == RouteKind.LAN }),
).filter { it.routes.isNotEmpty() }
