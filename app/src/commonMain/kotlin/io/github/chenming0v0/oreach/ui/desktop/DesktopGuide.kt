// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.ui.guide.GuideScene
import io.github.chenming0v0.oreach.ui.guide.GuideSeenStore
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

/** 引导已读记录：原型存在 localStorage，这里跟随桌面端 UI 层的数据生命周期，进程内保留。 */
internal object DesktopGuideSeen : GuideSeenStore {
    private var keys: Set<String> = emptySet()

    override fun read(): Set<String> = keys

    override fun write(keys: Set<String>) {
        this.keys = keys
    }
}

/** 讲到弹窗、菜单里的内容时替用户打开，离开这一步再收起。 */
class DesktopGuideScenes(private val model: DesktopModel) {
    private var opened: DesktopModal? = null
    private var popoverOpened = false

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
                model.popover = DesktopPopover(DesktopPopoverKind.ControlCenter)
                popoverOpened = true
            }
        }
    }

    private fun push(modal: DesktopModal) {
        model.modals += modal
        opened = modal
    }

    private fun close() {
        opened?.let { model.modals.remove(it) }
        opened = null
        if (popoverOpened) {
            model.popover = null
            popoverOpened = false
        }
    }
}
