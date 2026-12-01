// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.ui.guide.*

val LocalPhoneGuideTargets = staticCompositionLocalOf<GuideTargets?> { null }

/** 页面只登记实际控件；引导所用坐标随布局更新。 */
@Composable
fun Modifier.guide(id: String): Modifier {
    val targets = LocalPhoneGuideTargets.current ?: return this
    DisposableEffect(targets, id) { onDispose { targets.remove(id) } }
    return guideTarget(targets, id)
}

/** 只管理本引导打开的弹窗，不触发业务动作，也不关闭用户后来打开的弹窗。 */
internal class PhoneGuideScenes(private val state: PhoneUiState) {
    private var opened by mutableStateOf<PhoneModal?>(null)
    val ownsTop: Boolean get() = opened != null && state.top() === opened

    fun apply(scene: GuideScene?) {
        close()
        val modal = when (scene) {
            GuideScene.LOGIN -> PhoneModal.LoginPick()
            GuideScene.PICK_ROUTE -> state.detailId?.let { id ->
                state.devices.firstOrNull { it.id == id }?.let {
                    PhoneModal.ConnectRoute(id, DeviceMode.Control, state.defaultPick(id))
                }
            }
            GuideScene.ROUTE -> PhoneModal.RoutePick()
            GuideScene.ACCOUNT -> PhoneModal.Account()
            GuideScene.CONTROL_CENTER, null -> null
        } ?: return
        opened = modal
        state.modals.add(modal)
    }

    fun close() {
        opened?.let { state.modals.remove(it) }
        opened = null
    }
}

internal fun phoneGuideScreen(state: PhoneUiState): GuideScreen = when {
    state.detailId != null -> GuideScreen.DEVICE
    state.tab == PhoneTab.Devices -> GuideScreen.HOME
    state.tab == PhoneTab.Assist -> GuideScreen.ASSIST
    state.tab == PhoneTab.Servers -> GuideScreen.SERVERS
    else -> GuideScreen.ME
}

@Composable
internal fun PhoneGuideHost(state: PhoneUiState, registry: GuideRegistry, targets: GuideTargets, replay: Int) {
    val controller = rememberGuideController()
    val scenes = remember(state) { PhoneGuideScenes(state) }
    val screen = phoneGuideScreen(state)
    val signed = state.identities().isNotEmpty()
    val tailscaleOnly = state.tsLoggedIn && !state.officialLoggedIn && state.servers.none { it.loggedIn }
    DisposableEffect(scenes) { onDispose { scenes.close() } }
    LaunchedEffect(replay) {
        if (replay > 0) {
            registry.resetAll()
            controller.replay()
        }
    }
    GuideHost(
        registry = registry,
        screen = screen,
        targets = targets,
        isPhone = true,
        signed = signed,
        tailscaleOnly = tailscaleOnly,
        enabled = state.session == null && (state.top() == null || scenes.ownsTop),
        controller = controller,
        onScene = scenes::apply,
        onReplayFallback = {
            scenes.close()
            state.closeAll()
            state.selectTab(PhoneTab.Devices)
        },
    )
}
