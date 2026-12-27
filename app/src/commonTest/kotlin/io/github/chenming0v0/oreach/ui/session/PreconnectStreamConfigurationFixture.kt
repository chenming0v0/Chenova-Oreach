// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.DesktopModel
import io.github.chenming0v0.oreach.ui.desktop.preconnectStreamConfiguration
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import io.github.chenming0v0.oreach.ui.phone.preconnectStreamConfiguration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

internal val PRECONNECT_DEVICE = SavedDevice("peer", "测试主机", "profile-a")
internal val PRECONNECT_AUTH = MediaAuthorization("route", "profile-a", "session", "peer", "key", MediaRole.Client, 1u, 2000)
internal fun preconnectTestCapability(vararg fps: Int) = StreamConfigurationCapability(
    modes = fps.flatMap { rate -> listOf(MediaRole.Host, MediaRole.Client).map { role ->
        StreamModeEvidence(StreamMode(1280, 720, rate), "fixture-avc", role,
            StreamModeEvidenceLevel.ConfigureAccepted, "fixture-owner", 1000)
    } }, canConfigureNextStart = true,
)

/** 动作记录包裹真实 S0 store/owner，用于双平台界面回调测试。 */
internal class PreconnectTestActions : UiActions {
    val owner = StreamConfigurationOwner()
    private val store = StreamConfigurationStore(owner)
    override val state = MutableStateFlow(UiSnapshot(media = MediaUiState(streamConfiguration = owner.streamConfiguration.value)))
    val calls = mutableListOf<UiAction>()
    var beforeSave: suspend () -> Unit = {}
    var answer: UiResult? = null
    override suspend fun dispatch(action: UiAction): UiResult {
        calls += action
        check(action is UiAction.SaveNextStreamConfiguration) { "配置编辑不能触发连接、批准或停止" }
        beforeSave()
        answer?.let { return it }
        val result = store.saveNextStart(action.value, action.deviceKey)
        publish()
        return when (result) {
            is StreamChangeResult.SavedForNextStart -> UiResult.Completed("已保存，供下次连接使用")
            is StreamChangeResult.Failed -> UiResult.Unavailable(result.reason)
            is StreamChangeResult.Unsupported -> UiResult.Unavailable(result.reason)
            StreamChangeResult.AppliedInPlace, is StreamChangeResult.Current -> error("保存下次配置不能执行当前流切换")
        }
    }
    fun publish() { state.value = state.value.copy(media = state.value.media.copy(streamConfiguration = owner.streamConfiguration.value)) }
}

internal class PreconnectTestBinding(scope: CoroutineScope, desktop: Boolean, val actions: PreconnectTestActions) {
    val phone = if (desktop) null else PhoneUiState(scope, actions)
    val desktop = if (desktop) DesktopModel(scope, actions) else null
    init { update() }
    fun update() {
        phone?.applySnapshot(actions.state.value)
        desktop?.applySnapshot(actions.state.value)
    }
    fun editor(target: SavedDevice? = PRECONNECT_DEVICE, failed: Boolean = false) =
        phone?.preconnectStreamConfiguration(target, failed) ?: requireNotNull(desktop).preconnectStreamConfiguration(target, failed)
}
