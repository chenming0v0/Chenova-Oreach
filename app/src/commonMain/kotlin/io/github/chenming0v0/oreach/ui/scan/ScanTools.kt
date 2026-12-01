// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.scan

import androidx.compose.runtime.staticCompositionLocalOf

/** 平台工具属于当前扫描页面；识别仍由 ScanCameraContent 的回调交给预览确认。 */
interface ScanTools {
    val torchOn: Boolean
    fun toggleTorch()
    fun pickImage()
}

val LocalScanTools = staticCompositionLocalOf<ScanTools?> { null }
