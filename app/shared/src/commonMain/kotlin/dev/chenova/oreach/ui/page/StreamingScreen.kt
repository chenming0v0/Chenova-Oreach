// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.LocalStreaming
import dev.chenova.oreach.engine.StreamState
import dev.chenova.oreach.ui.stream.rgbaToImageBitmap
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Moonlight 串流窗口：Canvas 渲染帧 + 鼠标/键盘回传。
 */
@Composable
fun StreamingScreen(host: String, onBack: () -> Unit) {
    val bridge = LocalStreaming.current
    val state by bridge.state.collectAsState()
    val frame by bridge.frames.collectAsState()
    val focusRequester = remember { FocusRequester() }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(frame) {
        frame?.let {
            bitmap = runCatching { rgbaToImageBitmap(it.width, it.height, it.rgba) }.getOrNull()
        }
    }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = {
                bridge.stop()
                onBack()
            }) {
                Icon(imageVector = dev.chenova.oreach.ui.icon.AppIcons.Back, contentDescription = "断开")
            }
            Text(
                text = when (val s = state) {
                    is StreamState.Streaming -> "串流中 · $host"
                    is StreamState.Preparing -> s.message
                    is StreamState.Failed -> "失败：${s.message}"
                    StreamState.Idle -> "未连接"
                },
                color = Color.White,
                style = MiuixTheme.textStyles.body1,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                text = "断开",
                onClick = {
                    bridge.stop()
                    onBack()
                },
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }

        Box(
            Modifier.fillMaxSize()
                .onSizeChanged { canvasSize = it }
                .focusRequester(focusRequester)
                .focusable()
                .onKeyEvent { event ->
                    val pressed = event.type == KeyEventType.KeyDown
                    bridge.key(event.key.nativeKeyCode, pressed)
                    true
                }
                .pointerHoverIcon(PointerIcon.Default)
                .pointerInput(frame?.width, frame?.height, canvasSize) {
                    awaitPointerEventScope {
                        var leftDown = false
                        var rightDown = false
                        var middleDown = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val frameWidth = frame?.width ?: return@awaitPointerEventScope
                            val frameHeight = frame?.height ?: return@awaitPointerEventScope
                            val size = canvasSize
                            if (size.width <= 0 || size.height <= 0) continue

                            fun mapX(x: Float): Int =
                                ((x / size.width.toFloat()) * frameWidth).toInt().coerceIn(0, frameWidth - 1)

                            fun mapY(y: Float): Int =
                                ((y / size.height.toFloat()) * frameHeight).toInt().coerceIn(0, frameHeight - 1)

                            when (event.type) {
                                PointerEventType.Move -> {
                                    val pos = event.changes.first().position
                                    bridge.mousePosition(mapX(pos.x), mapY(pos.y), frameWidth, frameHeight)
                                }
                                PointerEventType.Scroll -> {
                                    val delta = event.changes.first().scrollDelta.y
                                    if (delta != 0f) bridge.scroll(-delta.toInt())
                                }
                                PointerEventType.Press, PointerEventType.Release -> {
                                    val buttons = event.buttons
                                    val left = buttons.isPrimaryPressed
                                    val right = buttons.isSecondaryPressed
                                    val middle = buttons.isTertiaryPressed
                                    if (left != leftDown) {
                                        leftDown = left
                                        bridge.mouseButton(1, left)
                                    }
                                    if (middle != middleDown) {
                                        middleDown = middle
                                        bridge.mouseButton(2, middle)
                                    }
                                    if (right != rightDown) {
                                        rightDown = right
                                        bridge.mouseButton(3, right)
                                    }
                                }
                            }
                        }
                    }
                },
        ) {
            val image = bitmap
            if (image != null) {
                Canvas(Modifier.fillMaxSize()) {
                    val scale = minOf(size.width / image.width, size.height / image.height)
                    val drawWidth = image.width * scale
                    val drawHeight = image.height * scale
                    drawImage(
                        image = image,
                        dstOffset = IntOffset(
                            ((size.width - drawWidth) / 2f).toInt(),
                            ((size.height - drawHeight) / 2f).toInt(),
                        ),
                        dstSize = IntSize(drawWidth.toInt(), drawHeight.toInt()),
                    )
                }
            } else {
                Text(
                    "等待首帧…",
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
    }
}
