// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.ui.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlin.math.roundToInt

internal fun remoteUiInput(event: RemoteInputEvent, capabilities: UiRemoteInputCapabilities, size: UiRemoteSize?): UiInput? = when (event) {
    is RemoteInputEvent.Button -> when (val button = event.button) {
        is RemoteButton.Keyboard -> if (capabilities.keyboard || !event.down) UiInput.Key(button.key.name, event.down) else null
        is RemoteButton.Mouse -> if (capabilities.mouseButtons || !event.down) UiInput.MouseButton(button.button.name.lowercase(), event.down) else null
    }
    is RemoteInputEvent.Text -> if (capabilities.text) UiInput.Text(event.text) else null
    is RemoteInputEvent.Scroll -> if (capabilities.scroll) UiInput.Scroll(event.horizontal, event.vertical) else null
    is RemoteInputEvent.RelativePointer -> if (capabilities.relativePointer && size != null && event.dx.isFinite() && event.dy.isFinite())
        UiInput.RelativePointer((event.dx * size.width).roundToInt(), (event.dy * size.height).roundToInt()) else null
}

/** 单消费者保证down/up和关闭输入的先后；scope由运行时持有，卸载后仍可排空释放。 */
internal class UiRemoteInputBridge(
    private val actions: UiActions,
    private val sessionId: String,
    private val generation: ULong,
    private val target: MediaTarget?,
    scope: CoroutineScope,
    private val configuration: () -> UiRemotePresentation,
    private val onFailure: (String) -> Unit,
) {
    var onResult: ((UiAction, UiResult) -> Unit)? = null
    private data class QueuedAction(val action: UiAction, val textResult: ((Boolean) -> Unit)?)

    private val queue = Channel<QueuedAction>(128, onUndeliveredElement = { pending -> pending.textResult?.invoke(false) })
    private var closed = false
    private fun matches(): Boolean {
        val media = actions.state.value.media
        return media.authorization?.sessionId == sessionId && media.authorization?.generation == generation &&
            (target == null || media.target == target)
    }
    private val worker = scope.launch {
        try {
            for ((action, textResult) in queue) {
                var accepted = false
                var failure: String? = null
                try {
                    if (!matches()) continue
                    if (action is UiAction.SetInputEnabled && !action.enabled || action == UiAction.Stop) release()
                    if (!matches()) continue
                    val result = actions.dispatch(action)
                    if (matches()) {
                        accepted = result is UiResult.Completed && result.inputEcho != null
                        failure = (result as? UiResult.Unavailable)?.reason
                        onResult?.invoke(action, result)
                    }
                } finally {
                    textResult?.invoke(accepted)
                    failure?.let(onFailure)
                }
            }
        } finally {
            withContext(NonCancellable) { release() }
        }
    }.apply {
        invokeOnCompletion {
            closed = true
            queue.cancel()
        }
    }
    private suspend fun release() {
        if (target != null && matches()) {
            val barrier = actions.inputBarrier
            val token = barrier?.capture(target)
            if (barrier == null || token != null) actions.dispatch(UiAction.SendInput(UiInput.ReleaseAll, target, token))
        }
    }
    /** 实例内固定lambda；重组不替换接收端，旧实例始终绑定旧目标。 */
    val input: (RemoteInputEvent) -> Unit = { event ->
        if (!closed && matches() && target != null) {
            val config = configuration()
            val converted = remoteUiInput(event, config.input, config.size)
            if (converted == null) onFailure("对端没有开放此输入能力")
            else submit(UiAction.SendInput(converted, target))
        }
    }
    fun submitText(value: String, onAccepted: (Boolean) -> Unit) {
        if (target == null || !configuration().input.text) onAccepted(false)
        else submit(UiAction.SendInput(UiInput.Text(value), target), onAccepted)
    }

    fun submit(action: UiAction) = submit(action, null)

    private fun submit(action: UiAction, textResult: ((Boolean) -> Unit)?) {
        if (closed || !matches()) { textResult?.invoke(false); return }
        val queued = if (action is UiAction.SendInput && actions.inputBarrier != null) {
            val token = action.token ?: action.target?.let { actions.inputBarrier?.capture(it) }
            if (token == null) { textResult?.invoke(false); return }
            action.copy(token = token)
        } else action
        if (!queue.trySend(QueuedAction(queued, textResult)).isSuccess) {
            closed = true; queue.close()
            textResult?.invoke(false)
            onFailure("输入队列拥塞，正在停止会话以释放按键")
            // 不在新会话上补发旧停止；队列中的事件先由当前worker排空。
            worker.invokeOnCompletion { if (matches()) scopeStop() }
        }
    }
    private val stopScope = scope
    private fun scopeStop() { stopScope.launch { if (matches()) actions.dispatch(UiAction.Stop) } }
    fun close() { if (!closed) { closed = true; queue.close() } }
    suspend fun join() = worker.join()
}
