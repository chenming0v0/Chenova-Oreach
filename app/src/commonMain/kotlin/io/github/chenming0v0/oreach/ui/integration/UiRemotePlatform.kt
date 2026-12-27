// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.domain.MediaUiState
import io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions

/** 尺寸来自本会话已认证的显示输出；不能使用UI尺寸或请求的编码配置。 */
data class UiRemoteSize(val width: Int, val height: Int) {
    init { require(width in 1..32767 && height in 1..32767) }
}
data class UiRemoteInputCapabilities(
    val keyboard: Boolean = false, val mouseButtons: Boolean = false, val text: Boolean = false,
    val scroll: Boolean = false, val relativePointer: Boolean = false,
) {
    val any: Boolean get() = keyboard || mouseButtons || text || scroll || relativePointer
}

data class UiRemotePresentation(
    val size: UiRemoteSize? = null,
    val input: UiRemoteInputCapabilities = UiRemoteInputCapabilities(),
    val touchModeAvailable: Boolean = false,
    val rightButtonAvailable: Boolean = false,
    val pointerCaptured: Boolean? = null,
    val minimized: Boolean = false,
    val minimize: (() -> Unit)? = null,
    val restore: (() -> Unit)? = null,
    val maximize: (() -> Unit)? = null,
    val pinchZoomAvailable: Boolean = false,
    val pictureInPicture: Boolean = false,
    val inputSuspended: Boolean = false,
    val enterPip: (() -> Unit)? = null,
    val presentationNotice: String? = null,
    val windowMaximized: Boolean = false,
    val displayOptionsAvailable: Boolean = false,
    val directImeAvailable: Boolean = false,
    val physicalKeyboardNames: List<String>? = null,
)

/** PiP 只投影窗口状态；观看权限和用户输入偏好仍由原会话决定。 */
internal fun UiRemotePresentation.withPresentation(runtime: io.github.chenming0v0.oreach.ui.session.RemoteRuntimeState) = runtime.copy(
    pictureInPicture = pictureInPicture, inputSuspended = inputSuspended, physicalKeyboardNames = physicalKeyboardNames,
)

/** 平台自行核对shared的authorization/target后投影；不改变现有MediaContent入口。 */
class UiRemotePlatform(
    val content: @Composable (MediaUiState, Modifier, RemoteSurfaceOptions) -> Unit,
    val presentation: @Composable (MediaUiState) -> UiRemotePresentation = { UiRemotePresentation() },
)
val LocalUiRemotePlatform = staticCompositionLocalOf<UiRemotePlatform?> { null }
