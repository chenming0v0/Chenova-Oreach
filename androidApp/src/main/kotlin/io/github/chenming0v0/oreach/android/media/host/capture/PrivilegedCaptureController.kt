// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture

import android.content.Context
import io.github.chenming0v0.oreach.android.media.MediaCoordinator
import io.github.chenming0v0.oreach.android.media.host.ProjectionService
import io.github.chenming0v0.oreach.android.privileges.AndroidPrivilegeManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

/** 跟随 Application 中的媒体所有者，界面关闭后仍可处理已经认证的连接。 */
internal class PrivilegedCaptureController(context: Context, coordinator: MediaCoordinator) {
    init {
        coordinator.scope.launch(Dispatchers.Main.immediate) {
            var requested: Pair<String, ULong>? = null
            coordinator.state.collect { state ->
                if (!state.active || state.phase == "stopping") {
                    requested = null
                    return@collect
                }
                val auth = state.authorization ?: return@collect
                val key = auth.sessionId to auth.generation
                if (!state.host || state.phase != "awaiting_permission" || requested == key ||
                    !AndroidPrivilegeManager.usesPrivilegedCapture) return@collect
                requested = key
                val owner = coordinator.projectionCallbacks()
                try {
                    AndroidPrivilegeManager.prepareInput()
                    val endpoint = AndroidPrivilegeManager.acquireInput()
                        ?: error("所选特权未就绪，请在手机上启动并授权 Root 或 Shizuku")
                    coordinator.configureCapture(auth, true, true)
                    ProjectionService.startPrivileged(context, endpoint, owner)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    requested = null
                    owner.onFailure("capture_unavailable", failure.message ?: "特权截屏启动失败")
                }
            }
        }
    }
}
