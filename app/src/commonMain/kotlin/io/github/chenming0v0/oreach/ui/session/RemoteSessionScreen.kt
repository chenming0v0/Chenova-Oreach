// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.keymap.KeymapEditOverlay
import io.github.chenming0v0.oreach.ui.keymap.KeymapLayer
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.keymap.MouseGlyph
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * 被控端桌面的通用画面：壁纸、底部任务栏、时钟。
 * 手机横屏远控和桌面远控窗口共用，不依赖任何平台实现。
 */
@Composable
fun RemoteDesktopStage(
    state: RemoteSessionState,
    modifier: Modifier = Modifier,
    showTaskbar: Boolean = true,
) {
    Box(modifier.background(RemotePalette.stage)) {
        RemoteDesktopThumbnail(Modifier.fillMaxSize())
        if (showTaskbar) {
            RemoteTaskbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(22.dp),
            )
        }
    }
}

@Composable
private fun RemoteTaskbar(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.background(Color(0xB814161E)),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(5) { index ->
            Box(
                Modifier
                    .size(11.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (index == 0) Color(0xFF3B82F6) else Color.White.copy(alpha = 0.75f)),
            )
            Spacer(Modifier.width(6.dp))
        }
        Box(Modifier.weight(1f))
        RemoteTaskbarClock(
            modifier = Modifier.padding(end = 10.dp),
        )
    }
}

/** 任务栏时钟：远控画面里只作为示意，按分钟走。 */
@Composable
private fun RemoteTaskbarClock(modifier: Modifier = Modifier) {
    var minuteOfDay by remember { mutableStateOf(9 * 60 + 41) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            minuteOfDay = (minuteOfDay + 1) % (24 * 60)
        }
    }
    BasicText(
        "${minuteOfDay / 60}:${(minuteOfDay % 60).toString().padStart(2, '0')}",
        modifier = modifier,
        style = TextStyle(fontSize = 9.5.sp, color = Color.White),
    )
}

/**
 * 手机横屏远控画面。
 *
 * 只依赖 [RemoteSessionState]、[KeymapState] 和回调，桌面端 / 手机端外壳都可以直接嵌入。
 * 计时和连接结果由宿主维护在 [RemoteSessionState.elapsedSeconds] 与 [RemoteSessionState.info] 里。
 */
@Composable
fun PhoneRemoteScreen(
    state: RemoteSessionState,
    keymap: KeymapState,
    modifier: Modifier = Modifier,
    onExit: () -> Unit = {},
    onMinimize: () -> Unit = {},
    onToast: (String) -> Unit = {},
    guideSeen: Boolean = true,
    onGuideDone: () -> Unit = {},
    onPowerAction: (restart: Boolean) -> Unit = {},
) {
    if (state.minimized) {
        MinimizedPlaceholder(
            state = state,
            onRestore = { state.minimized = false },
            modifier = modifier,
        )
        return
    }

    var guideStep by remember { mutableStateOf(0) }
    var powerConfirm by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(guideSeen) {
        if (!guideSeen && !state.watchOnly) {
            onGuideDone()
            guideStep = 1
        }
    }
    LaunchedEffect(state.echo, state.echoSeq) {
        val text = state.echo
        if (text.isEmpty()) return@LaunchedEffect
        delay(1500)
        if (state.echo == text) state.echo = ""
    }

    val keyboardOpen = state.keyboardTab != null
    val editOverlay = keymap.edit
    val barHidden = state.hideBar == HideBarMode.ALL ||
        (state.hideBar == HideBarMode.KEYMAP && keymap.on)
    val railWidth = if (state.fullscreen) 0.dp else 72.dp

    Box(modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(end = railWidth)
                .clipToBounds(),
        ) {
            PhoneStage(
                state = state,
                keymap = keymap,
                guideStep = guideStep,
                modifier = Modifier.fillMaxSize(),
            )
        }

        when {
            state.fullscreen -> {
                RemoteFullscreenHandle(
                    onClick = { state.toggleFullscreen() },
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
            keyboardOpen || editOverlay -> Unit
            barHidden && !state.panelOpen && guideStep == 0 -> {
                RemoteFab(
                    onClick = { state.openPanel(RemotePanelPage.MAIN) },
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 14.dp),
                )
            }
            else -> {
                RemoteRail(
                    panelOpen = state.panelOpen,
                    keyboardOpen = keyboardOpen,
                    tasksOpen = state.taskView,
                    onOps = {
                        if (state.panelOpen) state.closePanel() else state.openPanel(RemotePanelPage.MAIN)
                    },
                    onKeyboard = {
                        state.closePanel()
                        if (state.keyboardTab == null) state.keyboardTab = RemoteKeyboardTab.PC
                    },
                    onShowDesktop = {
                        state.taskView = false
                        state.showEcho("Win + D")
                    },
                    onTasks = {
                        state.taskView = !state.taskView
                        state.showEcho("Win + Tab")
                    },
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }

        if (state.panelOpen && !state.fullscreen) {
            Box(Modifier.fillMaxSize().padding(end = 72.dp)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                state.closePanel()
                            }
                        },
                )
                RemoteOperationPanel(
                    state = state,
                    keymap = keymap,
                    onNavigate = { state.navigate(it) },
                    onBack = { state.navigate(state.backFromPage()) },
                    onEcho = { state.showEcho(it) },
                    onToast = onToast,
                    onMinimize = onMinimize,
                    onExit = onExit,
                    onConfirmPower = { restart -> powerConfirm = restart },
                    onStartOperationGuide = {
                        state.closePanel()
                        guideStep = 1
                    },
                    onEditKeymap = {
                        state.closePanel()
                        state.keyboardTab = null
                        keymap.on = true
                        keymap.beginEdit()
                    },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(300.dp)
                        .fillMaxHeight(),
                )
            }
        }

        if (keyboardOpen) {
            RemoteKeyboardPanel(
                state = state,
                onEcho = { state.showEcho(it) },
                onClose = { state.keyboardTab = null },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .fillMaxHeight(0.74f),
            )
        }

        KeymapEditOverlay(
            state = keymap,
            onEcho = { state.showEcho(it) },
            onToast = onToast,
            modifier = Modifier.fillMaxSize(),
        )

        if (guideStep != 0) {
            OperationGuide(
                step = guideStep,
                onStep = { guideStep = it },
                onDone = {
                    guideStep = 0
                    onGuideDone()
                },
            )
        }

        if (powerConfirm != null) {
            val restart = powerConfirm == true
            val what = if (restart) "重启" else "关机"
            OreachConfirmDialog(
                title = "$what ${state.info.name}？",
                description = if (restart) {
                    "远控会断开，对方重启完成后可以重新连接"
                } else {
                    "远控会断开；关机后要等对方开机才能再连"
                },
                okLabel = what,
                onCancel = { powerConfirm = null },
                onConfirm = {
                    powerConfirm = null
                    onPowerAction(restart)
                    state.showEcho("已让 ${state.info.name} $what")
                },
            )
        }
    }
}

@Composable
private fun MinimizedPlaceholder(
    state: RemoteSessionState,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures { onRestore() }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            RemotePipCard(
                name = state.info.name,
                elapsedSeconds = state.elapsedSeconds,
                onRestore = onRestore,
            )
            Spacer(Modifier.height(14.dp))
            BasicText(
                "已切到小窗，远控仍在进行",
                style = TextStyle(fontSize = 13.sp, color = Color.White.copy(alpha = 0.7f)),
            )
        }
    }
}

@Composable
private fun PhoneStage(
    state: RemoteSessionState,
    keymap: KeymapState,
    guideStep: Int,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = if (state.fullscreen) Arrangement.Center else Arrangement.End,
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .aspectRatio(16f / 9f)
                    .clipToBounds()
                    .background(Color(0xFF0B1230)),
            ) {
                RemoteDesk(
                    state = state,
                    keymap = keymap,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (!state.fullscreen) {
            RemotePerformanceStats(
                state = state,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 26.dp, top = 26.dp),
                compact = true,
                withBackground = false,
            )
            ZoneStrip(
                onSecondaryRightMode = { state.rightButtonMode = it },
                onEcho = { state.showEcho(it) },
            )
        }
    }
}

@Composable
private fun RemoteDesk(
    state: RemoteSessionState,
    keymap: KeymapState,
    modifier: Modifier = Modifier,
) {
    var cursorX by remember { mutableStateOf(0.56f) }
    var cursorY by remember { mutableStateOf(0.40f) }
    val pointer = state.touchMode == TouchMode.POINTER
    val showCursor = pointer && !state.watchOnly
    val keymapOn = keymap.on
    val showMouse = !state.watchOnly && !keymapOn &&
        (if (pointer) state.showMouseButtons else state.virtualMouse)

    Box(
        modifier
            .pointerInput(state.rightButtonMode, state.watchOnly) {
                detectTapGestures { offset ->
                    if (state.watchOnly) return@detectTapGestures
                    cursorX = (offset.x / size.width).coerceIn(0f, 1f)
                    cursorY = (offset.y / size.height).coerceIn(0f, 1f)
                    state.showEcho(if (state.rightButtonMode) "右键单击" else "左键单击")
                }
            },
    ) {
        RemoteDesktopThumbnail(Modifier.fillMaxSize())
        RemoteTaskbar(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(22.dp),
        )

        if (showCursor) {
            PointerCursor(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .graphicsLayer {
                        translationX = cursorX * size.width
                        translationY = cursorY * size.height
                    },
            )
        }

        if (state.taskView) {
            TaskSwitcher(
                modifier = Modifier.fillMaxSize(),
                onClose = { state.taskView = false },
            )
        }

        KeymapLayer(
            state = keymap,
            onEcho = { state.showEcho(it) },
            modifier = Modifier.fillMaxSize(),
        )

        if (showMouse) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 34.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MouseButton(
                    side = "L",
                    label = if (state.rightButtonMode) "右键单击" else "左键单击",
                    onEcho = { state.showEcho(it) },
                )
                MouseButton(
                    side = "R",
                    label = "右键单击",
                    onEcho = { state.showEcho(it) },
                )
                WheelCluster(onEcho = { state.showEcho(it) })
            }
        }

        if (state.watchOnly) {
            Badge(
                text = "仅观看 · 不会操作对方",
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 32.dp),
            )
        }
        if (state.rightButtonMode) {
            Badge(
                text = "右键模式 · 松手恢复",
                background = RemotePalette.blue.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 32.dp),
            )
        }
        if (state.echo.isNotEmpty()) {
            BasicText(
                state.echo,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 14.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xD6141418))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                style = TextStyle(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.3.sp,
                    color = Color.White,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MouseButton(side: String, label: String, onEcho: (String) -> Unit) {
    SinkBox(
        onClick = { onEcho(label) },
        modifier = Modifier.size(46.dp),
        shape = CircleShape,
        color = Color(0x8C24242A),
        pressedScale = 0.9f,
    ) {
        Box(Modifier.fillMaxSize().border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
            MouseGlyph(side = side, size = 24.dp, tint = Color.White)
        }
    }
}

@Composable
private fun WheelCluster(onEcho: (String) -> Unit) {
    Column(
        modifier = Modifier
            .width(30.dp)
            .height(66.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(Color(0x8C24242A))
            .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(15.dp))
            .padding(vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SinkBox(
            onClick = { onEcho("滚轮向上") },
            modifier = Modifier.width(28.dp).height(26.dp),
            shape = RoundedCornerShape(13.dp),
            color = Color.Transparent,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Glyph("chev-u", 16.dp, Color.White, 2.4f)
            }
        }
        Box(Modifier.size(7.dp).background(RemotePalette.blue, CircleShape))
        SinkBox(
            onClick = { onEcho("滚轮向下") },
            modifier = Modifier.width(28.dp).height(26.dp),
            shape = RoundedCornerShape(13.dp),
            color = Color.Transparent,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Glyph("chev-d", 16.dp, Color.White, 2.4f)
            }
        }
    }
}

@Composable
private fun PointerCursor(modifier: Modifier = Modifier) {
    Canvas(modifier.size(15.dp, 21.dp)) {
        val sx = size.width / 15f
        val sy = size.height / 21f
        val path = Path().apply {
            moveTo(1.2f * sx, 1.2f * sy)
            lineTo(1.2f * sx, 16.8f * sy)
            lineTo(5.3f * sx, 12.9f * sy)
            lineTo(8.1f * sx, 19.3f * sy)
            lineTo(10.8f * sx, 18.1f * sy)
            lineTo(8.0f * sx, 11.9f * sy)
            lineTo(13.7f * sx, 11.9f * sy)
            close()
        }
        drawPath(path, Color.White)
        drawPath(path, Color(0xFF111111), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.2f * sx))
    }
}

@Composable
private fun Badge(text: String, modifier: Modifier = Modifier, background: Color = Color(0x8C000000)) {
    BasicText(
        text,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        style = TextStyle(fontSize = 12.sp, color = Color.White),
    )
}

@Composable
private fun TaskSwitcher(modifier: Modifier = Modifier, onClose: () -> Unit) {
    Box(
        modifier
            .background(Color(0x8C080C1C))
            .pointerInput(Unit) {
                detectTapGestures { onClose() }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Row(
            modifier = Modifier
                .padding(bottom = 34.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xB31E2028))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            listOf("桌面 1", "桌面 2").forEachIndexed { index, title ->
                Column(Modifier.width(104.dp)) {
                    BasicText(
                        title,
                        modifier = Modifier.padding(bottom = 4.dp),
                        style = TextStyle(fontSize = 10.5.sp, color = Color.White),
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(6.dp))
                            .then(
                                if (index == 0) {
                                    Modifier.border(2.dp, Color.White, RoundedCornerShape(6.dp))
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        RemoteDesktopThumbnail(Modifier.fillMaxSize())
                    }
                }
            }
            Column(Modifier.width(104.dp)) {
                BasicText(
                    "新建桌面",
                    modifier = Modifier.padding(bottom = 4.dp),
                    style = TextStyle(fontSize = 10.5.sp, color = Color.White),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.White.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("plus", 18.dp, Color.White, 2f)
                }
            }
        }
    }
}

/** 左侧三块热区：第一块按住时单击变右键，另外两块预留。 */
@Composable
private fun ZoneStrip(
    onSecondaryRightMode: (Boolean) -> Unit,
    onEcho: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .width(96.dp)
            .fillMaxHeight(),
    ) {
        repeat(3) { index ->
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(index) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            if (index == 0) {
                                onSecondaryRightMode(true)
                            } else {
                                onEcho("快捷操作键：敬请期待")
                            }
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                            }
                            if (index == 0) onSecondaryRightMode(false)
                        }
                    },
            )
        }
    }
}

/* —— 操控指南：三步 —— */

@Composable
private fun OperationGuide(
    step: Int,
    onStep: (Int) -> Unit,
    onDone: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .then(
                if (step == 3) Modifier else Modifier.background(Color(0xBD04060C)),
            ),
    ) {
        when (step) {
            1 -> GuideGestures()
            2 -> GuideZones()
            3 -> GuideOperationSpot()
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (step > 1) {
                SinkBox(
                    onClick = { onStep(step - 1) },
                    modifier = Modifier.size(46.dp),
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.14f),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Glyph("chev-l", 22.dp, Color.White, 2.2f)
                    }
                }
            }
            SinkBox(
                onClick = { if (step < 3) onStep(step + 1) else onDone() },
                modifier = Modifier.width(190.dp).height(46.dp),
                shape = RoundedCornerShape(23.dp),
                color = RemotePalette.blue,
                pressedScale = 0.94f,
            ) {
                Row(
                    Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        if (step < 3) "下一步" else "知道了",
                        style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
                    )
                    Spacer(Modifier.width(8.dp))
                    BasicText(
                        "$step/3",
                        style = TextStyle(fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.75f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun BoxScope.GuideGestures() {
    BasicText(
        "指针模式下的手势",
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 34.dp),
        style = TextStyle(
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
            color = Color.White,
        ),
    )
    Row(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 86.dp),
        horizontalArrangement = Arrangement.spacedBy(34.dp),
    ) {
        GuideCard("drag", "按下拖动", "按住屏幕拖，相当于按住左键拖拽")
        GuideCard("pinch", "双指放大", "两指张开放大画面，捏合缩小")
        GuideCard("scroll", "双指滚动", "两指上下滑，相当于滚动滚轮")
    }
}

@Composable
private fun GuideCard(kind: String, label: String, desc: String) {
    val t = rememberLoopFraction(2400)
    Column(
        modifier = Modifier.width(150.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(132.dp, 92.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f)),
                        start = Offset.Zero,
                        end = Offset(132f, 92f),
                    ),
                )
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp)),
        ) {
            when (kind) {
                "drag" -> {
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = 26.dp, y = 0.dp)
                            .width((80 * t).dp)
                            .height(2.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color.Transparent, RemotePalette.blue.copy(alpha = 0.9f)),
                                ),
                            ),
                    )
                    GuideDot(
                        modifier = Modifier.align(Alignment.CenterStart).offset(x = (26 + 80 * t).dp, y = 0.dp),
                    )
                }
                "pinch" -> {
                    val zoom = 1f + 0.65f * (1f - kotlin.math.abs(t * 2f - 1f))
                    Box(
                        Modifier
                            .align(Alignment.Center)
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                            }
                            .size(40.dp, 26.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.White.copy(alpha = 0.22f))
                            .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(5.dp)),
                    )
                    GuideDot(Modifier.align(Alignment.Center).offset(x = 16.dp, y = 12.dp))
                    GuideDot(Modifier.align(Alignment.Center).offset(x = -16.dp, y = -12.dp))
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = 18.dp, top = 10.dp)
                            .width(64.dp)
                            .offset(y = (-30 * t).dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        repeat(5) { index ->
                            Box(
                                Modifier
                                    .fillMaxWidth(if (index % 2 == 0) 0.7f else 1f)
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color.White.copy(alpha = 0.22f)),
                            )
                        }
                    }
                    GuideDot(Modifier.align(Alignment.CenterEnd).offset(x = (-16).dp, y = (14 - 30 * t).dp))
                    GuideDot(Modifier.align(Alignment.CenterEnd).offset(x = (-36).dp, y = (14 - 30 * t).dp))
                }
            }
        }
        BasicText(
            label,
            modifier = Modifier.padding(top = 14.dp),
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        BasicText(
            desc,
            modifier = Modifier.padding(top = 4.dp),
            style = TextStyle(fontSize = 11.5.sp, lineHeight = 17.sp, color = Color.White.copy(alpha = 0.62f), textAlign = TextAlign.Center),
        )
    }
}

@Composable
private fun GuideDot(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(Color.White)
            .border(6.dp, RemotePalette.blue.copy(alpha = 0.35f), CircleShape),
    )
}

@Composable
private fun GuideZones() {
    Row(
        modifier = Modifier
            .fillMaxHeight()
            .width(96.dp),
    ) {
        GuideZone(1, "右键模式", "按住这里时，单击变成右键", Color(0x8C3482FF))
        GuideZone(2, "快捷操作键 2", "敬请期待", Color(0x732FC46B))
        GuideZone(3, "快捷操作键 3", "敬请期待", Color(0x73FFA31A))
    }
}

@Composable
private fun RowScope.GuideZone(index: Int, title: String, desc: String, color: Color) {
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .background(color),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = (-7).dp)
                .size(14.dp)
                .clip(CircleShape)
                .background(Color.White)
                .border(4.dp, Color.White.copy(alpha = 0.25f), CircleShape),
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 112.dp)
                .width(300.dp),
        ) {
            BasicText(
                title,
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
            )
            BasicText(
                desc,
                style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.7f)),
            )
        }
    }
}

@Composable
private fun BoxScope.GuideOperationSpot() {
    Canvas(Modifier.fillMaxSize()) {
        val holeLeft = size.width - 66.dp.toPx()
        val holeTop = 24.dp.toPx()
        val holeW = 60.dp.toPx()
        val holeH = 66.dp.toPx()
        val scrim = Color(0xBD04060C)
        drawRect(scrim, Offset.Zero, Size(size.width, holeTop))
        drawRect(scrim, Offset(0f, holeTop + holeH), Size(size.width, size.height - holeTop - holeH))
        drawRect(scrim, Offset(0f, holeTop), Size(holeLeft, holeH))
        drawRect(scrim, Offset(holeLeft + holeW, holeTop), Size(size.width - holeLeft - holeW, holeH))
        drawRoundRect(
            color = RemotePalette.blue.copy(alpha = 0.9f),
            topLeft = Offset(holeLeft, holeTop),
            size = Size(holeW, holeH),
            cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
        )
    }
    Column(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = 34.dp, end = 92.dp)
            .width(300.dp),
        horizontalAlignment = Alignment.End,
    ) {
        BasicText(
            "在「操作」里开启按键映射",
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        BasicText(
            "为游戏和常用软件准备的键位方案，手机上也能像键盘鼠标一样操作",
            modifier = Modifier.padding(top = 4.dp),
            style = TextStyle(fontSize = 12.5.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.72f), textAlign = TextAlign.End),
        )
    }
}
