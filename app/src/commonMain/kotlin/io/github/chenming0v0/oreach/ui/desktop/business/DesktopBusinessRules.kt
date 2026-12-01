// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlin.math.roundToInt

/** 只提取公开配置，字段校验复用档案保存的解析规则。 */
internal data class DesktopServerCredential(val url: String, val fingerprint: String, val certificate: String = "")
internal fun parseDesktopCredential(raw: String): DesktopServerCredential {
    val parsed = io.github.chenming0v0.oreach.ui.scan.parseScanServerCode(raw)
    val certificate = if (raw.trim().startsWith("{")) parseObject(raw).text("certificate_pem").orEmpty() else ""
    return DesktopServerCredential(parsed.url, parsed.fingerprint, certificate)
}

internal fun sessionTargetMatches(snapshot: UiSnapshot, key: String?): Boolean {
    val auth = snapshot.media.authorization ?: return false
    val profile = if (auth.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else auth.profileId
    return key == SavedDevice(auth.peerDeviceId, "", profile).trustKey
}

/** 先贴近按钮下方；不足时翻到上方，最后限制在可见视口内。 */
internal fun desktopMenuPosition(anchor: Rect, menu: IntSize, viewport: IntSize, gap: Int, margin: Int, alignLeft: Boolean): IntOffset {
    val maxX = (viewport.width - margin - menu.width).coerceAtLeast(margin)
    val maxY = (viewport.height - margin - menu.height).coerceAtLeast(margin)
    val x = if (alignLeft) anchor.left.roundToInt() else anchor.right.roundToInt() - menu.width
    val below = anchor.bottom.roundToInt() + gap
    val y = if (below + menu.height <= viewport.height - margin) below else anchor.top.roundToInt() - gap - menu.height
    return IntOffset(x.coerceIn(margin, maxX), y.coerceIn(margin, maxY))
}
