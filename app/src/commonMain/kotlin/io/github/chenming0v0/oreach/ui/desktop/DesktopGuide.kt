// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.ui.guide.GuideScene
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import io.github.chenming0v0.oreach.ui.guide.guideTarget
import io.github.chenming0v0.oreach.ui.session.RemoteControlCenterState
import io.github.chenming0v0.oreach.ui.session.RemoteSessionState

/** 桌面端界面把可圈住的控件登记到当前引导目标表。 */
val LocalGuideTargets = staticCompositionLocalOf<GuideTargets?> { null }
internal val LocalDesktopGuideScenes = staticCompositionLocalOf<DesktopGuideScenes?> { null }

@Composable
fun Modifier.guide(id: String): Modifier {
    val targets = LocalGuideTargets.current ?: return this
    return guideTarget(targets, id)
}

/** 讲到弹窗、菜单里的内容时替用户打开，离开这一步再收起。 */
class DesktopGuideScenes(private val model: DesktopModel) {
    private var opened by mutableStateOf<DesktopModal?>(null)
    private var remote by mutableStateOf<RemoteSessionState?>(null)
    private var center by mutableStateOf<RemoteControlCenterState?>(null)
    private var openedCenter by mutableStateOf<RemoteControlCenterState?>(null)
    private val ownsCenter: Boolean get() = openedCenter?.let { it === center && it.expanded } == true
    private val ownsTop: Boolean get() = opened?.let { it.visible && model.modals.lastOrNull() === it } == true
    val ownsScene: Boolean get() = ownsTop || ownsCenter
    val available: Boolean get() = (model.modals.lastOrNull()?.visible != true || ownsTop) &&
        model.popover == null && (center?.expanded != true || ownsCenter)
    internal val remoteReady: Boolean get() = remote?.let {
        !it.minimized && !it.stopRequested && !it.runtime.stopping && it.runtime.error == null
    } == true
    internal val blocksRemoteInput: Boolean get() = model.guideController.active

    internal fun attachRemote(state: RemoteSessionState, ui: RemoteControlCenterState) {
        remote = state
        center = ui
    }

    internal fun detachRemote(ui: RemoteControlCenterState) {
        if (center !== ui) return
        if (openedCenter === ui) closeRemoteMenu()
        remote = null
        center = null
    }

    internal fun closeRemoteMenu(): Boolean {
        val menu = center?.takeIf { it.expanded } ?: return false
        menu.close()
        if (openedCenter === menu) openedCenter = null
        return true
    }

    fun apply(scene: GuideScene?) {
        close()
        if (scene == null || !available) return
        when (scene) {
            GuideScene.LOGIN -> push(LoginPickModal())
            GuideScene.PICK_ROUTE -> {
                val id = (model.view as? DesktopView.Device)?.id ?: return
                val d = model.visibleDevices().singleOrNull { it.id == id && !it.local } ?: return
                if (!d.canRequestControl || model.isMineControlled(d)) return
                push(ConnectRouteModal(id, "control", model.defaultPick(d), guidePreview = true))
            }
            GuideScene.ROUTE -> push(RouteModal())
            GuideScene.ACCOUNT -> push(AccountModal())
            GuideScene.CONTROL_CENTER -> {
                val menu = center ?: return
                openedCenter = menu
                menu.nested = null
                menu.section = io.github.chenming0v0.oreach.ui.session.ControlSection.MORE
                menu.expanded = true
            }
        }
    }

    private fun push(modal: DesktopModal) {
        model.modals.filter { !it.visible }.toList().forEach(model::finishModal)
        model.modals += modal
        opened = modal
    }

    fun close() {
        opened?.let { model.dismiss(it); if (model.modals.lastOrNull() !== it) model.finishModal(it) }
        opened = null
        if (ownsCenter) closeRemoteMenu()
        openedCenter = null
    }

    fun keep() { opened = null }
}
