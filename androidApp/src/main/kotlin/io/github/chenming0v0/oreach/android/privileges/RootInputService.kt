// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.content.Intent
import android.os.IBinder
import com.topjohnwu.superuser.ipc.RootService
import io.github.chenming0v0.oreach.android.media.host.input.InputUserService

/** 独立 Root 进程复用同一输入服务，应用 UID、owner 和会话校验统一由其执行。 */
class RootInputService : RootService() {
    private var input: InputUserService? = null

    override fun onBind(intent: Intent): IBinder = input ?: InputUserService(this).also { input = it }

    override fun onDestroy() {
        input?.destroy()
        input = null
        super.onDestroy()
    }
}
