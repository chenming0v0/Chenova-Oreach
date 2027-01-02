// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
    return guideTarget(targets, id)
}

/** 只管理本引导打开的弹窗，不触发业务动作，也不关闭用户后来打开的弹窗。 */
internal class PhoneGuideScenes(private val state: PhoneUiState) {
    private var opened by mutableStateOf<PhoneModal?>(null)
    val ownsTop: Boolean get() = opened?.let { !it.closing && state.top() === it } == true

    fun apply(scene: GuideScene?) {
        close()
        if (state.top()?.closing == false) return
        val modal = when (scene) {
            GuideScene.LOGIN -> PhoneModal.LoginPick()
            GuideScene.PICK_ROUTE -> state.currentDetail()?.takeIf { it.canRequestControl && !it.showsSession(state.session) }?.let { row ->
                state.resolveDevice(row.id)?.let { target ->
                    PhoneModal.ConnectRoute(row.id, DeviceMode.Control, state.defaultPick(row.id)).also { it.target = target }
                }
            }
            GuideScene.ROUTE -> PhoneModal.RoutePick()
            GuideScene.ACCOUNT -> PhoneModal.Account()
            GuideScene.CONTROL_CENTER, null -> null
        } ?: return
        state.modals.filter { it.closing }.toList().forEach(state::finishDismiss)
        opened = modal
        state.modals.add(modal)
    }

    fun close() {
        opened?.let { if (state.top() === it) it.closing = true else state.finishDismiss(it) }
        opened = null
    }

    fun keep() { opened = null }
}

internal fun phoneGuideScreen(state: PhoneUiState): GuideScreen = when {
    state.detailId != null -> GuideScreen.DEVICE
    state.tab == PhoneTab.Devices -> GuideScreen.HOME
    state.tab == PhoneTab.Assist -> GuideScreen.ASSIST
    state.tab == PhoneTab.Servers -> GuideScreen.SERVERS
    else -> GuideScreen.ME
}

@Composable
internal fun PhoneGuideHost(state: PhoneUiState, registry: GuideRegistry, targets: GuideTargets, controller: GuideController) {
    val scenes = remember(state) { PhoneGuideScenes(state) }
    val screen = phoneGuideScreen(state)
    val signed = state.identities().isNotEmpty()
    val tailscaleOnly = state.tsLoggedIn && !state.officialLoggedIn && state.servers.none { it.loggedIn }
    DisposableEffect(scenes) { onDispose { scenes.close() } }
    GuideHost(
        registry = registry,
        screen = screen,
        targets = targets,
        isPhone = true,
        signed = signed,
        tailscaleOnly = tailscaleOnly,
        enabled = (state.snapshot.account.loaded || state.snapshot.preview) && state.session == null &&
            (state.top()?.closing != false || scenes.ownsTop),
        controller = controller,
        onScene = scenes::apply,
        pageKey = state.detailId ?: screen,
        ownsScene = scenes.ownsTop,
        onKeepScene = scenes::keep,
        onReplayFallback = {
            scenes.close()
            state.closeAll()
            state.selectTab(PhoneTab.Devices)
        },
    )
}
