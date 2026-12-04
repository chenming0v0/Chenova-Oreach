// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.flow.StateFlow

/** Accepted只表示操作已交给真实store；连接成功必须观察媒体首帧。 */
sealed interface UiResult {
    data class Accepted(val message: String = "请求已提交") : UiResult
    data class Completed(val message: String, val inputEcho: String? = null) : UiResult
    data class Unavailable(val reason: String) : UiResult
}

enum class UiSessionMode { Control, View }
enum class UiWindowAction { Minimize, ToggleMaximize, Close }

sealed interface UiAction {
    data class Login(val profileId: String, val username: String, val password: String) : UiAction
    data class Logout(val profileId: String) : UiAction
    data object LogoutAll : UiAction
    data class SaveProfile(val name: String, val url: String, val fingerprint: String = "", val certificate: String = "",
        val trustConfirmed: Boolean = false, val existingProfileId: String? = null) : UiAction
    data class RemoveProfile(val profileId: String) : UiAction
    data class SelectProfile(val profileId: String) : UiAction
    data class PinIdentity(val identityId: String?) : UiAction
    data object RefreshAccounts : UiAction
    data class RefreshRegistrationMode(val profileId: String) : UiAction
    data class RegisterAccount(val profileId: String, val username: String, val password: String, val inviteCode: String) : UiAction
    data class RenameDevice(val profileId: String, val deviceId: String, val displayName: String, val userConfirmed: Boolean) : UiAction
    data object ClearRecent : UiAction
    data class RemoveRecent(val device: SavedDevice) : UiAction
    data class MoreDevices(val profileId: String) : UiAction
    data class RevokeDevice(val target: UiDeviceRevocation, val userConfirmed: Boolean) : UiAction
    data object InitializeTailscale : UiAction
    data object LoginTailscale : UiAction
    data class LoginTailscaleKey(val key: String) : UiAction
    data object LogoutTailscale : UiAction
    data class Discover(val device: SavedDevice, val port: String = "") : UiAction
    data class CancelDiscovery(val deviceKey: String) : UiAction
    data class SelectRoute(val routeId: String?) : UiAction
    data class MeasureServer(val profileId: String) : UiAction
    data object MeasureServers : UiAction
    data class MeasureDevice(val device: SavedDevice) : UiAction
    data class Listen(val profileId: String, val enabled: Boolean) : UiAction
    data class ListenTailnet(val enabled: Boolean, val port: String = TAILNET_MEDIA_PORT.toString()) : UiAction
    data class RequestApproval(val session: ControlSession) : UiAction
    data object ConfirmApproval : UiAction
    data object CancelApproval : UiAction
    data class Reject(val session: ControlSession) : UiAction
    data class CloseApproval(val session: ControlSession) : UiAction
    data class RequestTailnetApproval(val session: TailnetMediaSession) : UiAction
    data object ConfirmTailnetApproval : UiAction
    data object CancelTailnetApproval : UiAction
    data class RejectTailnet(val session: TailnetMediaSession) : UiAction
    data class CloseTailnet(val session: TailnetMediaSession) : UiAction
    /** 传入当前展示的真实route_id；不重新选线或自动刷新后偷偷替换它。 */
    data class Connect(val device: SavedDevice, val routeId: String, val mode: UiSessionMode,
        val userConfirmed: Boolean) : UiAction
    data object Stop : UiAction
    /** 先停止并释放，再重新发现；调用者仍需确认新的限时线路。 */
    data class PrepareReconnect(val device: SavedDevice, val mode: UiSessionMode) : UiAction
    data class SetInputEnabled(val enabled: Boolean) : UiAction
    data class SetVolume(val percent: Int) : UiAction
    data class SetFullscreen(val enabled: Boolean) : UiAction
    data class SaveNextStreamConfiguration(val value: StreamPreference) : UiAction
    data class ChangeCurrentStreamConfiguration(val target: MediaTarget, val value: StreamPreference) : UiAction
    data class ChangeRemoteDisplay(val target: MediaTarget, val id: String) : UiAction
    /** 目标在点击时固定，排队期间不能把旧会话输入送进新会话。 */
    data class SendInput(val input: UiInput, val target: MediaTarget? = null, val token: InputPauseToken? = null) : UiAction
    data class SetTheme(val mode: ThemeMode) : UiAction
    data class ToggleFavorite(val device: SavedDevice) : UiAction
    data class Window(val action: UiWindowAction) : UiAction
    data class Unsupported(val feature: String) : UiAction
}

sealed interface UiInput {
    data class Text(val value: String) : UiInput
    data class Key(val code: String, val down: Boolean) : UiInput
    data class MouseButton(val button: String, val down: Boolean) : UiInput
    data class Scroll(val horizontal: Int, val vertical: Int) : UiInput
    data class RelativePointer(val dx: Int, val dy: Int) : UiInput
    data object ReleaseAll : UiInput
}

interface UiActions {
    val state: StateFlow<UiSnapshot>
    val inputBarrier: MediaInputBarrier? get() = null
    suspend fun dispatch(action: UiAction): UiResult
}

/** 密码不进入共享快照；使用页面拥有的UiPasswordState按需读取。 */
data class UiSnapshot(
    val account: AccountState = AccountState(),
    val connection: ConnectionState = ConnectionState(),
    val tailscale: TailscaleState = TailscaleState(),
    val approval: ApprovalState = ApprovalState(),
    val tailnetApproval: TailnetApprovalState = TailnetApprovalState(),
    val media: MediaUiState = MediaUiState(),
    val library: DeviceLibraryState = DeviceLibraryState(),
    val theme: ThemeMode = ThemeMode.Dark,
    val mode: UiSessionMode = UiSessionMode.Control,
    val nowMillis: Long = 0,
    val preferenceError: String? = null,
    val preview: Boolean = false,
) {
    // 远控页面在停止时退出，资源所有权由 MediaStore 保留到真实回收完成。
    val liveClient: Boolean get() = media.authorization?.role == MediaRole.Client && media.retainsResources &&
        !media.stopping && media.phase !in listOf(MediaPhase.Stopping, MediaPhase.Closed)
    val streaming: Boolean get() = liveClient && media.phase == MediaPhase.Streaming && media.firstFrame && media.notice == null
    val inputAllowed: Boolean get() = mode == UiSessionMode.Control && media.canControl && media.platform.inputEnabled

}

fun interface UiWindowActions {
    fun perform(action: UiWindowAction): UiResult
    companion object {
        val Unavailable = UiWindowActions { UiResult.Unavailable("当前平台没有此窗口操作") }
    }
}
