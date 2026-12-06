// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*

internal fun StreamChangeResult.currentStreamUiResult(): UiResult = when (this) {
    StreamChangeResult.AppliedInPlace -> UiResult.Completed("当前码率已应用")
    is StreamChangeResult.Unsupported -> UiResult.Unavailable(reason)
    is StreamChangeResult.Failed -> UiResult.Unavailable(reason)
    is StreamChangeResult.SavedForNextStart -> UiResult.Unavailable("当前流请求返回了下次连接的保存结果")
    is StreamChangeResult.Current -> when (val value = result) {
        is CurrentStreamChangeResult.Applied -> UiResult.Completed("当前流配置已应用")
        is CurrentStreamChangeResult.Pending -> UiResult.Accepted("正在切换当前流，等待实际画面回执")
        is CurrentStreamChangeResult.Unsupported -> UiResult.Unavailable(value.error.detail)
        is CurrentStreamChangeResult.Rejected -> UiResult.Unavailable(value.error.detail)
        is CurrentStreamChangeResult.Failed -> UiResult.Unavailable(value.error.detail)
        is CurrentStreamChangeResult.Stopped -> UiResult.Unavailable("当前媒体流已停止")
        is CurrentStreamChangeResult.Idle -> UiResult.Unavailable("当前流尚未接收此切换请求")
    }
}
