// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.ui.guide.GuideScene
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import io.github.chenming0v0.oreach.ui.guide.guideTarget

/** 桌面端界面把可圈住的控件登记到当前引导目标表。 */
val LocalGuideTargets = staticCompositionLocalOf<GuideTargets?> { null }

@Composable
fun Modifier.guide(id: String): Modifier {
    val targets = LocalGuideTargets.current ?: return this
    DisposableEffect(targets, id) {
        onDispose { targets.remove(id) }
    }
    return guideTarget(targets, id)
}

/** 讲到弹窗、菜单里的内容时替用户打开，离开这一步再收起。 */
class DesktopGuideScenes(private val model: DesktopModel) {
    private var opened by mutableStateOf<DesktopModal?>(null)
    private var openedPopover by mutableStateOf<DesktopPopover?>(null)
    val ownsTop: Boolean get() = opened != null && model.modals.lastOrNull() === opened
    val ownsPopover: Boolean get() = openedPopover != null && model.popover === openedPopover
    val available: Boolean get() = (model.modals.isEmpty() || ownsTop) && (model.popover == null || ownsPopover)

    fun apply(scene: GuideScene?) {
        close()
        if (scene == null) return
        when (scene) {
            GuideScene.LOGIN -> push(LoginPickModal())
            GuideScene.PICK_ROUTE -> {
                val id = (model.view as? DesktopView.Device)?.id ?: return
                val d = model.device(id) ?: return
                push(ConnectRouteModal(id, "control", model.defaultPick(d)))
            }
            GuideScene.ROUTE -> push(RouteModal())
            GuideScene.ACCOUNT -> push(AccountModal())
            GuideScene.CONTROL_CENTER -> {
                openedPopover = DesktopPopover(DesktopPopoverKind.ControlCenter)
                model.popover = openedPopover
            }
        }
    }

    private fun push(modal: DesktopModal) {
        // 引导仅展示场景，不通过 openModal 触发线路查询。
        model.modals += modal
        opened = modal
    }

    fun close() {
        opened?.let { model.dismiss(it); model.finishModal(it) }
        opened = null
        if (ownsPopover) model.popover = null
        openedPopover = null
    }
}
